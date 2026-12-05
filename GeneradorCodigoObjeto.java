import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;

// GeneradorCodigoObjeto.java
// Unidad 4 — Generación de código objeto (Aho, capítulo 8).
//
// Recibe los cuádruplos YA OPTIMIZADOS y la tabla de símbolos del semántico y
// genera ensamblador 8086 de 16 bits en sintaxis MASM, que se ensambla con JWasm
// dentro de DOSBox (fase 9, ver EnsambladorDos):
//
//   include MACROS.LIB            → macros cls, marco, centrar, getche, muestra...
//   DATOS SEGMENT  ...            → variables, temporales y cadenas
//   PILA SEGMENT STACK ...
//   CODIGO SEGMENT ...            → presentación, programa, salida y rutinas
//
// Con setEmu8086(true) (java Main -emu8086) el archivo empieza con #make_exe#
// y el include va entre comillas (include 'MACROS.LIB'), la sintaxis documentada
// de emu8086, para poder abrirlo ahí. JWasm no acepta ninguna de las dos cosas:
// lee las comillas como parte del nombre del archivo.
//
// Solo se llama si todas las fases anteriores terminaron sin errores.
public class GeneradorCodigoObjeto {

    public static final String ARCHIVO_LIBRERIA = "MACROS.LIB";   // nombre 8.3 para DOS
    public static final Path RUTA_LIBRERIA = Path.of("recursos", ARCHIVO_LIBRERIA);

    // DOS (y emu8086) muestra el texto con la página de códigos 437: los acentos
    // y la ñ se convierten a sus bytes en esa página.
    private static final Charset CP437 = Charset.forName("IBM437");

    // Equipo y materia para la pantalla de presentación
    private static final String[] PRESENTACION = {
            "Compilador RAFI",
            "Equipo:",
            "Rafael Cervantes de la Cruz",
            "Alexis Alejandro Solis Santos",
            "Lenguajes y Autómatas 2",
            "Presiona una tecla para continuar...",
    };
    private static final int[] FILAS_PRESENTACION = { 5, 8, 10, 11, 14, 18 };

    // Cada cadena ocupa un búfer fijo: hasta LARGO_CADENA caracteres + '$'
    public static final int LARGO_CADENA = 80;

    // Marco que se queda en pantalla durante toda la ejecución (pantalla de
    // 80x25). No toca la última fila ni la última columna: la macro marco
    // escribe con INT 10h/0Eh y en la esquina inferior derecha desplazaría
    // toda la pantalla. Toda la salida y el eco del teclado van en el área
    // interna FILA_SUP..FILA_INF x COL_IZQ..COL_DER (un espacio de margen).
    public static final int MARCO_COL = 1, MARCO_FILA = 1, MARCO_ANCHO = 78, MARCO_ALTO = 23;
    public static final int FILA_SUP = MARCO_FILA + 1;                     // 2
    public static final int FILA_INF = MARCO_FILA + MARCO_ALTO - 2;        // 22
    public static final int COL_IZQ = MARCO_COL + 2;                       // 3
    public static final int COL_DER = MARCO_COL + MARCO_ANCHO - 3;         // 76
    private static final String TITULO_EJECUCION = " Ejecución de PROGFTE ";

    private List<Cuadruplo> codigo = new ArrayList<>();
    private Map<String, String[]> tablaSimbolos = new LinkedHashMap<>();
    private String asm = "";

    // ── Nombres en ensamblador ────────────────────────────────────────────────
    private final Map<String, String> nombresAsm = new LinkedHashMap<>();   // variable/temporal → nombre asm
    private final Set<String> nombresUsados = new HashSet<>();             // en minúsculas (MASM no distingue)
    private final List<String> temporales = new ArrayList<>();
    private final Map<String, String> literales = new LinkedHashMap<>();   // "texto" (con comillas) → c_N
    private final Map<String, String> mensajesLectura = new LinkedHashMap<>(); // variable → m_x
    private final List<String> advertencias = new ArrayList<>();

    // ── Fusión de relacional + ifFalse (se desactiva con: java Main -fusion) ──
    //   t = a < b ; ifFalse t goto L   →   MOV AX,a / CMP AX,b / JL SIG / JMP L / SIG:
    // Solo cuando t es un temporal que se usa únicamente en ese ifFalse.
    private boolean fusionActiva = true;

    // ── Modo emu8086 (java Main -emu8086): #make_exe# + include con comillas ──
    private boolean emu8086 = false;
    private final Set<Integer> fusionados = new HashSet<>(); // índices de los relacionales fusionados

    // ── Traducción ────────────────────────────────────────────────────────────
    private final List<Traduccion> traducciones = new ArrayList<>();
    private Traduccion actual;              // traducción del cuádruplo en curso
    private int contadorEtiquetas = 1;      // para SIG_n / REL_n / DIV_n
    private String ultimoParam = null;      // param pendiente de su call

    // Descriptores de registro (Aho 8.6): qué valores contiene cada registro.
    // Se guardan nombres en ensamblador (v_x, t3) o constantes ("5").
    private final Map<String, Set<String>> descriptores = new LinkedHashMap<>();

    // ── Una instrucción generada, con su fila de la tabla de costos ───────────
    public static class Instruccion {
        public enum Clase { INSTRUCCION, ETIQUETA, NOTA }
        public final Clase clase;
        public final String texto;        // MOV AX, v_y   /  L1   /  nota
        public final String desarrollo;   // AX = y
        public final String descripcion;
        public final int costo;

        Instruccion(Clase clase, String texto, String desarrollo, String descripcion, int costo) {
            this.clase = clase;
            this.texto = texto;
            this.desarrollo = desarrollo;
            this.descripcion = descripcion;
            this.costo = costo;
        }
    }

    // ── La traducción de un cuádruplo ─────────────────────────────────────────
    public static class Traduccion {
        public final int indice;
        public final Cuadruplo cuadruplo;
        public final List<Instruccion> instrucciones = new ArrayList<>();

        Traduccion(int indice, Cuadruplo cuadruplo) {
            this.indice = indice;
            this.cuadruplo = cuadruplo;
        }

        public int costo() {
            int total = 0;
            for (Instruccion ins : instrucciones) total += ins.costo;
            return total;
        }

        public int numInstrucciones() {
            int n = 0;
            for (Instruccion ins : instrucciones) if (ins.clase == Instruccion.Clase.INSTRUCCION) n++;
            return n;
        }
    }

    public void setFusion(boolean activa) { fusionActiva = activa; }

    public boolean isFusionActiva() { return fusionActiva; }

    public void setEmu8086(boolean activo) { emu8086 = activo; }

    public List<Traduccion> getTraducciones() { return traducciones; }

    public int costoTotal() {
        int total = 0;
        for (Traduccion t : traducciones) total += t.costo();
        return total;
    }

    public int totalInstrucciones() {
        int total = 0;
        for (Traduccion t : traducciones) total += t.numInstrucciones();
        return total;
    }

    // ── Punto de entrada ──────────────────────────────────────────────────────
    public String generar(List<Cuadruplo> codigo, Map<String, String[]> tablaSimbolos) {
        this.codigo = codigo;
        this.tablaSimbolos = tablaSimbolos;
        nombresAsm.clear();
        nombresUsados.clear();
        temporales.clear();
        literales.clear();
        mensajesLectura.clear();
        advertencias.clear();
        fusionados.clear();
        traducciones.clear();
        contadorEtiquetas = 1;
        ultimoParam = null;
        recolectarDatos();
        traducir();

        StringBuilder sb = new StringBuilder();
        if (emu8086) sb.append("#make_exe#\n\n");
        sb.append("; ").append("=".repeat(70)).append("\n");
        sb.append(";  Codigo objeto 8086 generado por el compilador RAFI (Unidad 4)\n");
        if (emu8086) {
            sb.append(";  Ensamblar con emu8086: requiere ").append(ARCHIVO_LIBRERIA)
              .append(" en la misma carpeta\n");
        } else {
            sb.append(";  Ensamblar y enlazar en DOSBox: jwasmr -mz progfte.asm\n");
            sb.append(";  (requiere ").append(ARCHIVO_LIBRERIA).append(" en la misma carpeta)\n");
        }
        sb.append("; ").append("=".repeat(70)).append("\n\n");
        if (emu8086) sb.append("include '").append(ARCHIVO_LIBRERIA).append("'\n\n");
        else sb.append("include ").append(ARCHIVO_LIBRERIA).append("\n\n");

        generarSegmentoDatos(sb);
        sb.append("PILA SEGMENT STACK\n");
        sb.append("    DW 256 DUP(0)\n");
        sb.append("PILA ENDS\n\n");
        generarSegmentoCodigo(sb);

        asm = sb.toString();
        return asm;
    }

    public String getAsm() { return asm; }

    public List<String> getAdvertencias() { return advertencias; }

    // ── Recolección de datos ──────────────────────────────────────────────────
    // Recorre los cuádruplos para saber qué temporales, cadenas literales y
    // mensajes de lectura hay que declarar en el segmento de datos.
    private void recolectarDatos() {
        // Todas las variables del usuario, en el orden de la declaración
        for (String var : tablaSimbolos.keySet()) nombresAsm.put(var, nombreUnico("v_" + sanear(var)));

        SortedSet<Integer> numerosTemp = new TreeSet<>();
        for (int i = 0; i < codigo.size(); i++) {
            Cuadruplo c = codigo.get(i);
            for (String campo : new String[]{ c.arg1, c.arg2, c.resultado }) {
                if (esTemporal(campo)) numerosTemp.add(Integer.parseInt(campo.substring(1)));
                if (ContextoOptimizacion.esCadena(campo) && !literales.containsKey(campo)) {
                    literales.put(campo, "c_" + (literales.size() + 1));
                }
            }
            if (c.op.equals("call") && (c.arg1.equals("leerdig") || c.arg1.equals("leercad"))
                    && i > 0 && codigo.get(i - 1).op.equals("param")) {
                String var = codigo.get(i - 1).arg1;
                if (!mensajesLectura.containsKey(var)) {
                    mensajesLectura.put(var, nombreUnico("m_" + sanear(var)));
                }
            }
        }
        // Relacionales que se fusionan con el ifFalse siguiente: su temporal ya
        // no se guarda en memoria, así que tampoco se declara.
        Set<String> tempsFusionados = new HashSet<>();
        if (fusionActiva) {
            for (int i = 0; i + 1 < codigo.size(); i++) {
                Cuadruplo c = codigo.get(i), sig = codigo.get(i + 1);
                if (SALTOS_RELACIONALES.containsKey(c.op) && sig.op.equals("ifFalse")
                        && sig.arg1.equals(c.resultado) && esTemporal(c.resultado)
                        && apariciones(c.resultado) == 2) {
                    fusionados.add(i);
                    tempsFusionados.add(c.resultado);
                }
            }
        }
        for (int n : numerosTemp) {
            String t = "t" + n;
            if (tempsFusionados.contains(t)) continue;
            temporales.add(t);
            nombresAsm.put(t, nombreUnico(t));
        }
    }

    // Veces que un nombre aparece en cualquier campo de los cuádruplos
    private int apariciones(String nombre) {
        int n = 0;
        for (Cuadruplo c : codigo) {
            if (nombre.equals(c.arg1)) n++;
            if (nombre.equals(c.arg2)) n++;
            if (nombre.equals(c.resultado)) n++;
        }
        return n;
    }

    private boolean esTemporal(String s) {
        return s != null && s.matches("t\\d+") && !tablaSimbolos.containsKey(s);
    }

    private String tipoDe(String variable) {
        String[] info = tablaSimbolos.get(variable);
        return info == null ? "entero" : info[0]; // los temporales son entero o booleano
    }

    private boolean esCadenaOperando(String s) {
        return ContextoOptimizacion.esCadena(s) || (tablaSimbolos.containsKey(s) && "cadena".equals(tipoDe(s)));
    }

    // Deja solo letras ASCII, dígitos y '_' (RAFI acepta letras con acento o ñ)
    private static String sanear(String nombre) {
        StringBuilder sb = new StringBuilder();
        for (char ch : nombre.toCharArray()) {
            if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9') || ch == '_') {
                sb.append(ch);
            } else {
                sb.append('_').append(Integer.toHexString(ch).toUpperCase());
            }
        }
        return sb.toString();
    }

    // MASM no distingue mayúsculas: 'Edad' y 'edad' necesitan nombres distintos
    private String nombreUnico(String base) {
        String nombre = base;
        for (int k = 2; nombresUsados.contains(nombre.toLowerCase()); k++) nombre = base + "_" + k;
        nombresUsados.add(nombre.toLowerCase());
        return nombre;
    }

    // ── Operandos ─────────────────────────────────────────────────────────────
    // Traduce un operando de cuádruplo a su forma en ensamblador:
    //   variable/temporal → v_x / tN     entero → inmediato de 16 bits
    //   verdadero/falso   → 1 / 0        "texto" → c_N (etiqueta de la cadena)
    private String operando(String s) {
        if (ContextoOptimizacion.esEntero(s)) return String.valueOf(entero16(s));
        if (s.equals("verdadero")) return "1";
        if (s.equals("falso"))     return "0";
        if (ContextoOptimizacion.esCadena(s)) return literales.get(s);
        String n = nombresAsm.get(s);
        if (n == null) throw new IllegalStateException("Operando desconocido en el codigo objeto: " + s);
        return n;
    }

    private static boolean esInmediato(String s) {
        return ContextoOptimizacion.esEntero(s) || ContextoOptimizacion.esBooleano(s);
    }

    // Java calcula con int de 32 bits; el 8086 con 16. Una constante fuera de
    // rango (p. ej. producida por el plegado) se trunca igual que lo haría el
    // 8086 al desbordarse, y se avisa en el reporte.
    private int entero16(String s) {
        long v = Long.parseLong(s);
        short corto = (short) v;
        if (v != corto) {
            String aviso = "La constante " + s + " no cabe en 16 bits; se usa " + corto
                    + " (el 8086 trabaja con enteros de -32768 a 32767)";
            if (!advertencias.contains(aviso)) advertencias.add(aviso);
        }
        return corto;
    }

    // ── Segmento de datos ─────────────────────────────────────────────────────
    private void generarSegmentoDatos(StringBuilder sb) {
        sb.append("DATOS SEGMENT\n");
        sb.append("    ; --- Textos de la presentacion ---\n");
        for (int i = 0; i < PRESENTACION.length; i++) {
            sb.append(declaracion("PRES_" + (i + 1), cadenaDB(PRESENTACION[i]), null));
        }
        sb.append(declaracion("MSG_TITULO", cadenaDB(TITULO_EJECUCION), null));
        sb.append(declaracion("MSG_SALIR", cadenaDB("Presiona una tecla para salir..."), null));

        sb.append("\n    ; --- Variables del programa (tabla de simbolos) ---\n");
        if (tablaSimbolos.isEmpty()) sb.append("    ; (ninguna)\n");
        for (Map.Entry<String, String[]> e : tablaSimbolos.entrySet()) {
            String tipo = e.getValue()[0];
            String def;
            switch (tipo) {
                case "cadena":   def = "DB " + (LARGO_CADENA + 1) + " DUP('$')"; break;
                case "booleano": def = "DW 0"; break;           // falso = 0, verdadero = 1
                default:         def = "DW 0"; break;
            }
            sb.append(declaracion(nombresAsm.get(e.getKey()), def, tipo + " " + e.getKey()));
        }

        sb.append("\n    ; --- Temporales del codigo intermedio optimizado ---\n");
        if (temporales.isEmpty()) sb.append("    ; (ninguno)\n");
        for (String t : temporales) sb.append(declaracion(nombresAsm.get(t), "DW 0", "temporal"));

        if (!literales.isEmpty()) {
            sb.append("\n    ; --- Cadenas literales ---\n");
            for (Map.Entry<String, String> e : literales.entrySet()) {
                String texto = e.getKey().substring(1, e.getKey().length() - 1);
                if (texto.indexOf('$') >= 0) {
                    advertencias.add("La cadena " + e.getKey() + " contiene '$': al imprimirse"
                            + " (PONER_CAD) se corta en ese caracter");
                }
                if (texto.length() > LARGO_CADENA) {
                    advertencias.add("La cadena " + e.getKey() + " tiene mas de " + LARGO_CADENA
                            + " caracteres: al copiarse a una variable se recorta");
                }
                sb.append(declaracion(e.getValue(), cadenaDB(texto), null));
            }
        }

        if (!mensajesLectura.isEmpty()) {
            sb.append("\n    ; --- Mensajes de leerdig / leercad (los mismos que el Ejecutor) ---\n");
            for (Map.Entry<String, String> e : mensajesLectura.entrySet()) {
                String texto = tipoDe(e.getKey()).equals("cadena")
                        ? "Ingresa una CADENA para '" + e.getKey() + "': "
                        : "Ingresa un valor ENTERO para '" + e.getKey() + "': ";
                sb.append(declaracion(e.getValue(), cadenaDB(texto), null));
            }
        }

        Set<String> usadas = rutinasUsadas();
        if (!usadas.isEmpty()) sb.append("\n    ; --- Datos de las rutinas de apoyo ---\n");
        if (usadas.contains("NUEVA_LINEA")) {
            sb.append(declaracion("FILA_ACT", "DB " + FILA_SUP, "fila del cursor dentro del marco"));
            sb.append(declaracion("COL_ACT", "DB " + COL_IZQ, "columna del cursor dentro del marco"));
        }
        if (usadas.contains("ERROR_DIV0")) {
            sb.append(declaracion("MSG_DIV0", cadenaDB("Error en tiempo de ejecución: "
                    + InterpreteCuadruplos.MENSAJE_DIV_CERO), null));
            sb.append(declaracion("MSG_DETENIDA", cadenaDB("Ejecución detenida."), null));
        }
        if (usadas.contains("LEER_DIG") || usadas.contains("LEER_CAD")) {
            // Búfer de LEER_LINEA: [máximo][leídos][caracteres...]
            sb.append(declaracion("BUF_LECTURA", "DB " + LARGO_CADENA + ", 0, "
                    + (LARGO_CADENA + 1) + " DUP(0)", "bufer de LEER_LINEA"));
        }
        if (usadas.contains("LEER_DIG")) {
            sb.append(declaracion("MSG_INVALIDO",
                    cadenaDB("  Eso no es un número entero válido, intenta de nuevo."), null));
            sb.append(declaracion("LDIG_MSG", "DW 0", "direccion del mensaje de leerdig"));
            sb.append(declaracion("LDIG_NEG", "DB 0", "1 si el numero leido es negativo"));
            sb.append(declaracion("LDIG_HAY", "DB 0", "1 si se leyo al menos un digito"));
        }
        sb.append("DATOS ENDS\n\n");
    }

    private static String declaracion(String nombre, String definicion, String comentario) {
        String linea = String.format("    %-12s %s", nombre, definicion);
        if (comentario != null) linea = String.format("%-48s ; %s", linea, comentario);
        return linea + "\n";
    }

    // Convierte un texto a los operandos de un DB terminado en '$'.
    // Los caracteres imprimibles van entre comillas simples; la comilla simple,
    // el '$' y los bytes fuera de ASCII (acentos en CP437) van como números,
    // para que el ensamblador nunca se confunda con el delimitador.
    public static String cadenaDB(String texto) {
        List<String> partes = new ArrayList<>();
        StringBuilder tramo = new StringBuilder();
        for (byte b : texto.getBytes(CP437)) {
            int v = b & 0xFF;
            if (v >= 32 && v < 127 && v != '\'' && v != '$') {
                tramo.append((char) v);
            } else {
                if (tramo.length() > 0) { partes.add("'" + tramo + "'"); tramo.setLength(0); }
                partes.add(String.valueOf(v));
            }
        }
        if (tramo.length() > 0) partes.add("'" + tramo + "'");
        partes.add("'$'");
        return "DB " + String.join(", ", partes);
    }

    // ── Segmento de código ────────────────────────────────────────────────────
    private void generarSegmentoCodigo(StringBuilder sb) {
        sb.append("CODIGO SEGMENT\n");
        sb.append("    ASSUME CS:CODIGO, DS:DATOS, SS:PILA, ES:DATOS\n\n");
        sb.append("INICIO:\n");
        sb.append("    MOV AX, DATOS\n");
        sb.append("    MOV DS, AX\n");
        sb.append("    MOV ES, AX\n\n");

        generarPresentacion(sb);

        sb.append("    ; ").append("=".repeat(60)).append("\n");
        sb.append("    ; Programa RAFI\n");
        sb.append("    ; ").append("=".repeat(60)).append("\n");
        generarPrograma(sb);

        sb.append("DESPEDIDA:\n");
        generarDespedida(sb);
        sb.append("FIN_PROG:\n");
        sb.append("    MOV AH, 4Ch\n");
        sb.append("    INT 21h\n\n");

        generarRutinas(sb);

        sb.append("CODIGO ENDS\n");
        sb.append("END INICIO\n");
    }

    // Pantalla inicial con las macros de MACROS.LIB
    private void generarPresentacion(StringBuilder sb) {
        sb.append("    ; --- Presentacion (macros de ").append(ARCHIVO_LIBRERIA).append(") ---\n");
        sb.append("    cls\n");
        sb.append("    marco 5, 2, 70, 20\n");
        for (int i = 0; i < PRESENTACION.length; i++) {
            sb.append("    centrar ").append(FILAS_PRESENTACION[i]).append(", PRES_").append(i + 1).append("\n");
        }
        sb.append("    getche\n");
        sb.append("    cls\n");
        sb.append("    ; --- Marco de la ejecucion: se queda en pantalla hasta salir ---\n");
        sb.append("    marco ").append(MARCO_COL).append(", ").append(MARCO_FILA).append(", ")
                .append(MARCO_ANCHO).append(", ").append(MARCO_ALTO).append("\n");
        sb.append("    centrar ").append(MARCO_FILA).append(", MSG_TITULO\n\n");
    }

    // Código traducido: cada cuádruplo como comentario, seguido de sus instrucciones
    private void generarPrograma(StringBuilder sb) {
        if (traducciones.isEmpty()) sb.append("    ; (el programa no tiene cuadruplos)\n");
        for (Traduccion t : traducciones) {
            sb.append("\n    ; (").append(t.indice).append(") ").append(t.cuadruplo.aTresDirecciones().trim()).append("\n");
            for (Instruccion ins : t.instrucciones) {
                switch (ins.clase) {
                    case ETIQUETA: sb.append(ins.texto).append(":\n"); break;
                    case NOTA:     sb.append("    ; ").append(ins.texto).append("\n"); break;
                    default:
                        sb.append(String.format("    %-28s ; %s%n", ins.texto, ins.desarrollo));
                }
            }
        }
        sb.append("\n");
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  TRADUCCIÓN DE CUÁDRUPLOS A 8086
    // ══════════════════════════════════════════════════════════════════════════

    // Operador relacional → salto condicional con signo que se toma si es VERDADERO
    private static final Map<String, String> SALTOS_RELACIONALES = Map.of(
            "<", "JL", ">", "JG", "==", "JE", "<=", "JLE", ">=", "JGE", "<>", "JNE");

    private static final Set<String> REGISTROS = Set.of(
            "AX", "BX", "CX", "DX", "SI", "DI", "SP", "BP",
            "AH", "AL", "BH", "BL", "CH", "CL", "DH", "DL", "CS", "DS", "ES", "SS");

    private void traducir() {
        descriptores.put("AX", new HashSet<>());
        descriptores.put("BX", new HashSet<>());
        vaciarDescriptores();

        for (int i = 0; i < codigo.size(); i++) {
            Cuadruplo c = codigo.get(i);
            actual = new Traduccion(i, c);
            traducciones.add(actual);

            if (fusionados.contains(i - 1)) {
                nota("Fusionado con el cuadruplo " + (i - 1) + ": el salto ya se genero alli");
                continue;
            }
            if (fusionados.contains(i)) {
                traducirRelacionalFusionado(c, codigo.get(i + 1).resultado);
                continue;
            }

            switch (c.op) {
                case "etiq":    traducirEtiqueta(c); break;
                case "goto":    traducirGoto(c); break;
                case "ifFalse": traducirIfFalse(c); break;
                case "=":       traducirCopia(c); break;
                case "+": case "-": case "y": case "o":
                                traducirBinario(c); break;
                case "*":       traducirMultiplicacion(c); break;
                case "/":       traducirDivision(c); break;
                case "menos":   traducirUnario(c, "NEG AX", "AX = -AX", "Cambia el signo (complemento a dos)"); break;
                case "no":      traducirUnario(c, "XOR AX, 1", "AX = AX xor 1", "Niega el booleano (0 <-> 1)"); break;
                case "param":   traducirParam(i, c); break;
                case "call":    traducirCall(c); break;
                default:
                    if (SALTOS_RELACIONALES.containsKey(c.op)) traducirRelacional(c);
                    else throw new IllegalStateException("Cuadruplo no soportado en codigo objeto: " + c.aTresDirecciones());
            }
        }
    }

    // ── Emisión y costos ──────────────────────────────────────────────────────
    private void emitir(String texto, String desarrollo, String descripcion) {
        actual.instrucciones.add(new Instruccion(Instruccion.Clase.INSTRUCCION,
                texto, desarrollo, descripcion, costo(texto)));
    }

    private void etiqueta(String nombre, String descripcion) {
        actual.instrucciones.add(new Instruccion(Instruccion.Clase.ETIQUETA, nombre, nombre + ":", descripcion, 0));
    }

    private void nota(String texto) {
        actual.instrucciones.add(new Instruccion(Instruccion.Clase.NOTA, texto, "", texto, 0));
    }

    private String nuevaEtiqueta(String prefijo) {
        return prefijo + "_" + (contadorEtiquetas++);
    }

    // Modelo de costos del Aho (pág. 515): 1 por la instrucción + 1 por cada
    // operando que esté en memoria o sea una constante (inmediato, o la
    // dirección destino de un salto o CALL). Los registros no suman.
    //   MOV AX, v_y → 2     ADD AX, BX → 1     MOV v_x, AX → 2     JMP L1 → 2
    public static int costo(String instruccion) {
        String s = instruccion.trim();
        if (s.toUpperCase().startsWith("REP ")) s = s.substring(4).trim(); // el prefijo no es operando
        int esp = s.indexOf(' ');
        if (esp < 0) return 1;                      // CWD, RET...
        int costo = 1;
        for (String operando : s.substring(esp + 1).split(",")) {
            String o = operando.trim();
            if (!o.isEmpty() && !REGISTROS.contains(o.toUpperCase())) costo++;
        }
        return costo;
    }

    // ── Descriptores de registro (getReg sencillo) ────────────────────────────
    private Set<String> desc(String reg) { return descriptores.get(reg); }

    private void vaciarDescriptores() {
        for (Set<String> d : descriptores.values()) d.clear();
    }

    // El valor de 'nombre' en memoria cambió: ningún registro lo conserva
    private void invalidar(String nombreAsm) {
        for (Set<String> d : descriptores.values()) d.remove(nombreAsm);
    }

    // Nombre del operando para mostrarlo en el desarrollo (nombre RAFI)
    private static String rafi(String s) {
        if (s.equals("verdadero")) return "1";
        if (s.equals("falso"))     return "0";
        return s;
    }

    // getReg: deja el valor de s en el registro 'reg' con la carga más barata.
    //  - si ya está en 'reg', no se emite nada
    //  - si está en el otro registro, MOV reg, otro (costo 1)
    //  - si no, MOV reg, memoria/inmediato (costo 2)
    private void cargar(String reg, String s) {
        String op = operando(s);
        if (desc(reg).contains(op)) {
            nota(reg + " ya contiene " + rafi(s) + ": no se vuelve a cargar (getReg)");
            return;
        }
        for (String otro : descriptores.keySet()) {
            if (!otro.equals(reg) && desc(otro).contains(op)) {
                emitir("MOV " + reg + ", " + otro, reg + " = " + rafi(s),
                        "Copia " + rafi(s) + " desde " + otro + ", que ya lo tenia (getReg)");
                desc(reg).clear();
                desc(reg).addAll(desc(otro));
                return;
            }
        }
        emitir("MOV " + reg + ", " + op, reg + " = " + rafi(s),
                esInmediato(s) ? "Carga la constante " + rafi(s) + " en " + reg
                               : "Carga " + rafi(s) + " de memoria en " + reg);
        desc(reg).clear();
        desc(reg).add(op);
    }

    // Segundo operando de una operación: registro si ya lo tiene, si no memoria/inmediato
    private String fuente(String s) {
        String op = operando(s);
        for (String reg : descriptores.keySet()) if (desc(reg).contains(op)) return reg;
        return op;
    }

    // MOV destino, AX  y actualiza descriptores
    private void guardarAX(String destino) {
        String op = operando(destino);
        emitir("MOV " + op + ", AX", rafi(destino) + " = AX", "Guarda el resultado en " + rafi(destino));
        invalidar(op);
        desc("AX").add(op);
    }

    // ── etiq / goto ───────────────────────────────────────────────────────────
    private void traducirEtiqueta(Cuadruplo c) {
        etiqueta(c.resultado, "Etiqueta destino de salto (no genera codigo)");
        vaciarDescriptores();   // se puede llegar desde otro punto: no se sabe qué hay en los registros
    }

    private void traducirGoto(Cuadruplo c) {
        emitir("JMP " + c.resultado, "goto " + c.resultado, "Salto incondicional");
        vaciarDescriptores();
    }

    // ── ifFalse x goto L ──────────────────────────────────────────────────────
    // Los saltos condicionales del 8086 solo alcanzan ±128 bytes: se usa el
    // salto inverso, que brinca un JMP (siempre corto), y el JMP llega a L
    // sin importar la distancia.
    private void traducirIfFalse(Cuadruplo c) {
        if (c.arg1.equals("verdadero")) {
            nota("Condicion siempre verdadera: nunca salta, no genera codigo");
            return;
        }
        if (c.arg1.equals("falso")) {
            emitir("JMP " + c.resultado, "goto " + c.resultado, "Condicion siempre falsa: salto incondicional");
            vaciarDescriptores();
            return;
        }
        String x = fuente(c.arg1);
        emitir("CMP " + x + ", 0", rafi(c.arg1) + " - 0", "Compara " + rafi(c.arg1) + " con falso (0)");
        saltoSiFalso("JNE", c.resultado);
    }

    // jcc se toma cuando la condición es VERDADERA (brinca el JMP); si es falsa, JMP L
    private void saltoSiFalso(String jcc, String destino) {
        String sig = nuevaEtiqueta("SIG");
        emitir(jcc + " " + sig, "si verdadero ir a " + sig, "Salto corto: condicion verdadera, continua");
        emitir("JMP " + destino, "goto " + destino, "Condicion falsa: salto cercano (sin limite de 128 bytes)");
        etiqueta(sig, "Continua cuando la condicion es verdadera");
        // A SIG solo se llega desde el jcc de arriba: los descriptores siguen valiendo
    }

    // ── x = y ─────────────────────────────────────────────────────────────────
    private void traducirCopia(Cuadruplo c) {
        if (esCadenaOperando(c.resultado)) {
            emitir("LEA SI, " + operando(c.arg1), "SI = &" + rafi(c.arg1), "Direccion de la cadena origen");
            emitir("LEA DI, " + operando(c.resultado), "DI = &" + c.resultado, "Direccion del bufer destino");
            emitir("CALL COPIAR_CAD", c.resultado + " = " + rafi(c.arg1), "Copia la cadena hasta el '$'");
            return;
        }
        String destino = operando(c.resultado);
        if (esInmediato(c.arg1) && !desc("AX").contains(operando(c.arg1))) {
            // Constante directa a memoria: MOV v_x, 5 (costo 3) en vez de MOV AX,5 + MOV v_x,AX (costo 4)
            emitir("MOV " + destino + ", " + operando(c.arg1), c.resultado + " = " + rafi(c.arg1),
                    "Guarda la constante directamente en memoria");
            invalidar(destino);
            return;
        }
        cargar("AX", c.arg1);
        guardarAX(c.resultado);
    }

    // ── t = a op b   (+ - y o) ────────────────────────────────────────────────
    private void traducirBinario(Cuadruplo c) {
        String a = c.arg1, b = c.arg2;
        boolean conmutativo = !c.op.equals("-");
        // getReg: si AX ya tiene b (y no a), en una operación conmutativa se intercambian
        if (conmutativo && desc("AX").contains(operando(b)) && !desc("AX").contains(operando(a))) {
            String tmp = a; a = b; b = tmp;
        }
        String mnemonico, simbolo, verbo;
        switch (c.op) {
            case "+": mnemonico = "ADD"; simbolo = "+";   verbo = "Suma";  break;
            case "-": mnemonico = "SUB"; simbolo = "-";   verbo = "Resta"; break;
            case "y": mnemonico = "AND"; simbolo = "and"; verbo = "Y logico (0/1) con"; break;
            default:  mnemonico = "OR";  simbolo = "or";  verbo = "O logico (0/1) con"; break;
        }
        cargar("AX", a);
        emitir(mnemonico + " AX, " + fuente(b), "AX = AX " + simbolo + " " + rafi(b), verbo + " " + rafi(b));
        desc("AX").clear();
        guardarAX(c.resultado);
    }

    // ── t = a * b ─────────────────────────────────────────────────────────────
    // IMUL del 8086 solo acepta registro o memoria (no inmediato); deja DX:AX,
    // se usa la parte baja AX (16 bits).
    private void traducirMultiplicacion(Cuadruplo c) {
        String a = c.arg1, b = c.arg2;
        if (desc("AX").contains(operando(b)) && !desc("AX").contains(operando(a))) {
            String tmp = a; a = b; b = tmp;
        }
        cargar("AX", a);
        if (esInmediato(b) && !desc("BX").contains(operando(b))) cargar("BX", b);
        emitir("IMUL " + fuente(b), "DX:AX = AX * " + rafi(b), "Multiplica con signo (se usa AX)");
        desc("AX").clear();
        guardarAX(c.resultado);
    }

    // ── t = a / b ─────────────────────────────────────────────────────────────
    // CWD extiende el signo de AX a DX; IDIV deja el cociente en AX (trunca
    // hacia cero, igual que Java). Si el divisor no es una constante distinta
    // de cero, se verifica antes: dividir entre 0 debe fallar como el original.
    private void traducirDivision(Cuadruplo c) {
        cargar("AX", c.arg1);
        boolean seguro = esInmediato(c.arg2) && entero16(c.arg2) != 0;
        if (!seguro || esInmediato(c.arg2)) cargar("BX", c.arg2);
        if (!seguro) {
            String sig = nuevaEtiqueta("DIV");
            emitir("CMP BX, 0", "BX - 0", "Verifica que el divisor no sea cero");
            emitir("JNE " + sig, "si BX <> 0 ir a " + sig, "Divisor valido: continua");
            emitir("JMP ERROR_DIV0", "goto ERROR_DIV0", "Division entre cero: termina con error");
            etiqueta(sig, "Divisor distinto de cero");
        }
        emitir("CWD", "DX:AX = AX", "Extiende el signo de AX a DX");
        emitir("IDIV " + fuente(c.arg2), "AX = DX:AX / " + rafi(c.arg2), "Division entera con signo");
        desc("AX").clear();
        guardarAX(c.resultado);
    }

    // ── t = menos a   /   t = no a ───────────────────────────────────────────
    private void traducirUnario(Cuadruplo c, String instruccion, String desarrollo, String descripcion) {
        cargar("AX", c.arg1);
        emitir(instruccion, desarrollo, descripcion);
        desc("AX").clear();
        guardarAX(c.resultado);
    }

    // ── t = a rel b ───────────────────────────────────────────────────────────
    //   MOV AX,a / CMP AX,b / MOV AX,1 / Jcc REL / MOV AX,0 / REL: / MOV t,AX
    // MOV no altera las banderas, y Jcc solo brinca una instrucción (corto).
    private void traducirRelacional(Cuadruplo c) {
        comparar(c);
        String rel = nuevaEtiqueta("REL");
        emitir("MOV AX, 1", "AX = 1", "Supone verdadero (MOV no cambia banderas)");
        emitir(SALTOS_RELACIONALES.get(c.op) + " " + rel, "si " + rafi(c.arg1) + " " + c.op + " "
                + rafi(c.arg2) + " ir a " + rel, "Salto corto si la comparacion es verdadera");
        emitir("MOV AX, 0", "AX = 0", "Era falsa");
        etiqueta(rel, "AX tiene 1 (verdadero) o 0 (falso)");
        desc("AX").clear();
        guardarAX(c.resultado);
    }

    // Fusión: t = a rel b ; ifFalse t goto L  →  CMP + salto, sin guardar t
    private void traducirRelacionalFusionado(Cuadruplo c, String destino) {
        nota("Fusion con el ifFalse siguiente: no se calcula " + c.resultado + " como 0/1");
        comparar(c);
        saltoSiFalso(SALTOS_RELACIONALES.get(c.op), destino);
    }

    // Deja las banderas de "a comparado con b". Enteros y booleanos: CMP directo.
    // Cadenas: COMPARAR_CAD deja AX = -1, 0 o 1 (orden de compareTo de Java).
    private void comparar(Cuadruplo c) {
        if (esCadenaOperando(c.arg1)) {
            emitir("LEA SI, " + operando(c.arg1), "SI = &" + rafi(c.arg1), "Direccion de la primera cadena");
            emitir("LEA DI, " + operando(c.arg2), "DI = &" + rafi(c.arg2), "Direccion de la segunda cadena");
            emitir("CALL COMPARAR_CAD", "AX = comparar(" + rafi(c.arg1) + ", " + rafi(c.arg2) + ")",
                    "AX = -1, 0 o 1 segun el orden de las cadenas");
            desc("AX").clear();
            emitir("CMP AX, 0", "AX - 0", "Banderas segun el resultado de la comparacion");
            return;
        }
        cargar("AX", c.arg1);
        emitir("CMP AX, " + fuente(c.arg2), "AX - " + rafi(c.arg2), "Compara " + rafi(c.arg1) + " con " + rafi(c.arg2));
    }

    // ── param / call ──────────────────────────────────────────────────────────
    // El param deja el argumento donde lo espera la rutina; el call la invoca.
    //   impdig: AX = valor        impcad: DX = &cadena
    //   leerdig: DX = &mensaje → AX = número leído
    //   leercad: DX = &mensaje, DI = &bufer de la variable
    // Las rutinas conservan todos los registros salvo los que devuelven (AX).
    private void traducirParam(int i, Cuadruplo c) {
        ultimoParam = c.arg1;
        String rutina = "";
        for (int k = i + 1; k < codigo.size(); k++) {
            if (codigo.get(k).op.equals("call")) { rutina = codigo.get(k).arg1; break; }
        }
        switch (rutina) {
            case "impdig":
                cargar("AX", c.arg1);
                break;
            case "impcad":
                emitir("LEA DX, " + operando(c.arg1), "DX = &" + rafi(c.arg1), "Direccion de la cadena a imprimir");
                break;
            case "leerdig":
                emitir("LEA DX, " + mensajesLectura.get(c.arg1), "DX = &mensaje",
                        "Mensaje que pide el valor de " + c.arg1);
                break;
            case "leercad":
                emitir("LEA DX, " + mensajesLectura.get(c.arg1), "DX = &mensaje",
                        "Mensaje que pide el valor de " + c.arg1);
                emitir("LEA DI, " + operando(c.arg1), "DI = &" + c.arg1, "Bufer donde se guarda la cadena");
                break;
            default:
                throw new IllegalStateException("param sin call conocido: " + c.aTresDirecciones());
        }
    }

    private void traducirCall(Cuadruplo c) {
        switch (c.arg1) {
            case "impdig":
                emitir("CALL IMP_DIG", "imprimir AX", "Imprime el entero con signo y salta de linea");
                break;
            case "impcad":
                emitir("CALL IMP_CAD", "imprimir [DX]", "Imprime la cadena y salta de linea");
                break;
            case "leerdig":
                emitir("CALL LEER_DIG", "AX = entero leido", "Lee un entero con signo del teclado");
                desc("AX").clear();
                guardarAX(ultimoParam);
                break;
            case "leercad":
                emitir("CALL LEER_CAD", ultimoParam + " = cadena leida", "Lee una cadena del teclado");
                break;
            default:
                throw new IllegalStateException("call desconocido: " + c.aTresDirecciones());
        }
        ultimoParam = null;
    }

    // Antes de terminar: "Presiona una tecla para salir..." centrado en la
    // última fila interna del marco, para que la salida no desaparezca al cerrar
    // el .exe. Toda salida termina con NUEVA_LINEA, así que esa fila está libre
    // (o es la fila vacía donde quedó el cursor). Al final el cursor baja a la
    // última fila de la pantalla para que DOS no escriba sobre el marco.
    private void generarDespedida(StringBuilder sb) {
        sb.append("    ; --- Fin: esperar una tecla antes de salir ---\n");
        sb.append("    centrar ").append(FILA_INF).append(", MSG_SALIR\n");
        sb.append("    getche\n");
        sb.append("    gotoxy 0, 24\n");
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  RUTINAS DE APOYO (PROC al final del segmento de código)
    // ══════════════════════════════════════════════════════════════════════════
    // Solo se emiten las que el programa usa. Usan instrucciones simples (sin
    // macros) para poder calcular su costo, y conservan todos los registros
    // salvo AX cuando es el valor devuelto (LEER_DIG, COMPARAR_CAD): por eso los
    // descriptores de registro siguen valiendo después de un CALL.
    // Los saltos condicionales internos son cortos y llegan a lo sumo unas
    // pocas instrucciones; los que cruzan la rutina usan salto inverso + JMP.

    private static final List<String> ORDEN_RUTINAS = List.of(
            "IMP_DIG", "IMP_CAD", "LEER_DIG", "LEER_CAD", "COPIAR_CAD", "COMPARAR_CAD", "ERROR_DIV0",
            "LEER_LINEA", "PONER_CAD", "PONER_CAR", "NUEVA_LINEA");

    // Rutinas de pantalla que necesita cada rutina del programa: toda la
    // salida y el eco del teclado pasan por PONER_CAR / NUEVA_LINEA (dentro del marco)
    private static final Map<String, List<String>> DEPENDENCIAS = Map.of(
            "IMP_DIG", List.of("PONER_CAR", "NUEVA_LINEA"),
            "IMP_CAD", List.of("PONER_CAD", "PONER_CAR", "NUEVA_LINEA"),
            "LEER_DIG", List.of("LEER_LINEA", "PONER_CAD", "PONER_CAR", "NUEVA_LINEA"),
            "LEER_CAD", List.of("LEER_LINEA", "PONER_CAD", "PONER_CAR", "NUEVA_LINEA"),
            "ERROR_DIV0", List.of("PONER_CAD", "PONER_CAR", "NUEVA_LINEA"));

    // Rutinas a las que llama (CALL) o salta (JMP ERROR_DIV0) el programa traducido
    public Set<String> rutinasUsadas() {
        Set<String> usadas = new LinkedHashSet<>();
        for (Traduccion t : traducciones) {
            for (Instruccion ins : t.instrucciones) {
                if (ins.clase != Instruccion.Clase.INSTRUCCION) continue;
                String[] p = ins.texto.split("\\s+");
                if (p.length == 2 && (p[0].equals("CALL") || p[0].equals("JMP")) && ORDEN_RUTINAS.contains(p[1])) {
                    usadas.add(p[1]);
                }
            }
        }
        for (String r : new ArrayList<>(usadas)) usadas.addAll(DEPENDENCIAS.getOrDefault(r, List.of()));
        Set<String> ordenadas = new LinkedHashSet<>();
        for (String r : ORDEN_RUTINAS) if (usadas.contains(r)) ordenadas.add(r);
        return ordenadas;
    }

    private void generarRutinas(StringBuilder sb) {
        Set<String> usadas = rutinasUsadas();
        if (usadas.isEmpty()) return;
        sb.append("; ").append("=".repeat(70)).append("\n");
        sb.append(";  Rutinas de apoyo\n");
        sb.append("; ").append("=".repeat(70)).append("\n");
        for (String r : usadas) sb.append(textoRutina(r)).append("\n");
    }

    // Instrucciones (sin etiquetas, comentarios ni PROC/ENDP) de una rutina,
    // para la tabla de costos
    public static List<String> instruccionesRutina(String nombre) {
        List<String> r = new ArrayList<>();
        for (String linea : textoRutina(nombre).split("\n")) {
            String s = linea;
            int pc = s.indexOf(';');
            if (pc >= 0 && !s.substring(0, pc).contains("'")) s = s.substring(0, pc);
            s = s.trim();
            if (s.isEmpty() || s.endsWith(":") || s.endsWith(" PROC") || s.endsWith(" ENDP")) continue;
            r.add(s);
        }
        return r;
    }

    public static String descripcionRutina(String nombre) {
        switch (nombre) {
            case "IMP_DIG":      return "Imprime AX como entero con signo + salto de linea";
            case "IMP_CAD":      return "Imprime la cadena de DX ('$') + salto de linea";
            case "LEER_DIG":     return "Muestra el mensaje de DX y lee un entero en AX (repite si es invalido)";
            case "LEER_CAD":     return "Muestra el mensaje de DX y lee una cadena en el bufer DI";
            case "COPIAR_CAD":   return "Copia la cadena SI al bufer DI (hasta " + LARGO_CADENA + " caracteres)";
            case "COMPARAR_CAD": return "Compara las cadenas SI y DI: AX = -1, 0 o 1";
            case "ERROR_DIV0":   return "Mensaje de division entre cero y fin del programa";
            case "LEER_LINEA":   return "Lee una linea con eco dentro del marco (Enter, retroceso)";
            case "PONER_CAD":    return "Escribe la cadena de DX ('$') dentro del marco";
            case "PONER_CAR":    return "Escribe AL dentro del marco (parte la linea si no cabe)";
            case "NUEVA_LINEA":  return "Baja una fila dentro del marco (desplaza el interior al fondo)";
            default:             return "";
        }
    }

    public static String textoRutina(String nombre) {
        switch (nombre) {
            case "IMP_DIG": return String.join("\n",
                    "; Imprime AX como entero con signo y salta de linea",
                    "IMP_DIG PROC",
                    "    PUSH AX",
                    "    PUSH BX",
                    "    PUSH CX",
                    "    PUSH DX",
                    "    CMP AX, 0",
                    "    JGE IMPD_POSITIVO",
                    "    PUSH AX",
                    "    MOV AL, '-'",
                    "    CALL PONER_CAR",
                    "    POP AX",
                    "    NEG AX                   ; -32768 queda 8000h: DIV sin signo lo trata como 32768",
                    "IMPD_POSITIVO:",
                    "    XOR CX, CX               ; CX = cantidad de digitos",
                    "    MOV BX, 10",
                    "IMPD_DIVIDE:",
                    "    XOR DX, DX",
                    "    DIV BX                   ; AX = AX / 10, DX = residuo (digito)",
                    "    PUSH DX",
                    "    INC CX",
                    "    CMP AX, 0",
                    "    JNE IMPD_DIVIDE",
                    "IMPD_ESCRIBE:",
                    "    POP DX",
                    "    MOV AL, DL",
                    "    ADD AL, '0'",
                    "    CALL PONER_CAR",
                    "    LOOP IMPD_ESCRIBE",
                    "    CALL NUEVA_LINEA",
                    "    POP DX",
                    "    POP CX",
                    "    POP BX",
                    "    POP AX",
                    "    RET",
                    "IMP_DIG ENDP");
            case "IMP_CAD": return String.join("\n",
                    "; Imprime la cadena (terminada en '$') que apunta DX y salta de linea",
                    "IMP_CAD PROC",
                    "    CALL PONER_CAD",
                    "    CALL NUEVA_LINEA",
                    "    RET",
                    "IMP_CAD ENDP");
            case "LEER_DIG": return String.join("\n",
                    "; Muestra el mensaje de DX y lee un entero con signo (devuelve AX).",
                    "; Acepta espacios alrededor y signo + o -; si la entrada no es un",
                    "; entero, avisa y vuelve a pedirlo (igual que el Ejecutor). Los",
                    "; valores fuera de -32768..32767 dan la vuelta (16 bits).",
                    "LEER_DIG PROC",
                    "    PUSH BX",
                    "    PUSH CX",
                    "    PUSH DX",
                    "    PUSH SI",
                    "    MOV LDIG_MSG, DX",
                    "LDIG_PEDIR:",
                    "    MOV DX, LDIG_MSG",
                    "    CALL PONER_CAD",
                    "    CALL LEER_LINEA          ; con eco dentro del marco, termina con Enter",
                    "    CALL NUEVA_LINEA",
                    "    LEA SI, BUF_LECTURA",
                    "    XOR CH, CH",
                    "    MOV CL, [SI+1]           ; CX = caracteres leidos",
                    "    ADD SI, 2",
                    "    XOR AX, AX               ; AX = acumulador",
                    "    MOV LDIG_NEG, 0",
                    "    MOV LDIG_HAY, 0",
                    "LDIG_ESPACIO1:",
                    "    CMP CX, 0",
                    "    JNE LDIG_HAY_ESPACIO",
                    "    JMP LDIG_FIN             ; cruza la rutina: JMP sin limite de distancia",
                    "LDIG_HAY_ESPACIO:",
                    "    CMP BYTE PTR [SI], ' '",
                    "    JNE LDIG_SIGNO",
                    "    INC SI",
                    "    DEC CX",
                    "    JMP LDIG_ESPACIO1",
                    "LDIG_SIGNO:",
                    "    CMP BYTE PTR [SI], '-'",
                    "    JNE LDIG_MAS",
                    "    MOV LDIG_NEG, 1",
                    "    JMP LDIG_QUITA_SIGNO",
                    "LDIG_MAS:",
                    "    CMP BYTE PTR [SI], '+'",
                    "    JNE LDIG_DIGITO",
                    "LDIG_QUITA_SIGNO:",
                    "    INC SI",
                    "    DEC CX",
                    "LDIG_DIGITO:",
                    "    CMP CX, 0",
                    "    JNE LDIG_HAY_CARACTER",
                    "    JMP LDIG_FIN",
                    "LDIG_HAY_CARACTER:",
                    "    MOV BL, [SI]",
                    "    CMP BL, '0'",
                    "    JB LDIG_ESPACIO2",
                    "    CMP BL, '9'",
                    "    JA LDIG_ESPACIO2",
                    "    SUB BL, '0'",
                    "    XOR BH, BH",
                    "    PUSH BX",
                    "    MOV BX, 10",
                    "    MUL BX                   ; AX = AX * 10 (DX se descarta)",
                    "    POP BX",
                    "    ADD AX, BX               ; AX = AX + digito",
                    "    MOV LDIG_HAY, 1",
                    "    INC SI",
                    "    DEC CX",
                    "    JMP LDIG_DIGITO",
                    "LDIG_ESPACIO2:",
                    "    CMP BYTE PTR [SI], ' '   ; despues del numero solo se aceptan espacios",
                    "    JNE LDIG_INVALIDO",
                    "    INC SI",
                    "    DEC CX",
                    "    CMP CX, 0",
                    "    JNE LDIG_ESPACIO2",
                    "LDIG_FIN:",
                    "    CMP LDIG_HAY, 1",
                    "    JNE LDIG_INVALIDO",
                    "    CMP LDIG_NEG, 1",
                    "    JNE LDIG_LISTO",
                    "    NEG AX",
                    "LDIG_LISTO:",
                    "    POP SI",
                    "    POP DX",
                    "    POP CX",
                    "    POP BX",
                    "    RET",
                    "LDIG_INVALIDO:",
                    "    LEA DX, MSG_INVALIDO",
                    "    CALL PONER_CAD",
                    "    CALL NUEVA_LINEA",
                    "    JMP LDIG_PEDIR",
                    "LEER_DIG ENDP");
            case "LEER_CAD": return String.join("\n",
                    "; Muestra el mensaje de DX y lee una cadena en el bufer que apunta DI",
                    "; (hasta " + LARGO_CADENA + " caracteres, se termina con '$')",
                    "LEER_CAD PROC",
                    "    PUSH AX",
                    "    PUSH CX",
                    "    PUSH DX",
                    "    PUSH SI",
                    "    PUSH DI",
                    "    CALL PONER_CAD",
                    "    CALL LEER_LINEA          ; con eco dentro del marco, termina con Enter",
                    "    CALL NUEVA_LINEA",
                    "    LEA SI, BUF_LECTURA",
                    "    XOR CH, CH",
                    "    MOV CL, [SI+1]           ; CX = caracteres leidos",
                    "    ADD SI, 2",
                    "    CLD",
                    "    REP MOVSB                ; copia DS:SI -> ES:DI",
                    "    MOV BYTE PTR [DI], '$'",
                    "    POP DI",
                    "    POP SI",
                    "    POP DX",
                    "    POP CX",
                    "    POP AX",
                    "    RET",
                    "LEER_CAD ENDP");
            case "COPIAR_CAD": return String.join("\n",
                    "; Copia la cadena de SI al bufer de DI (hasta " + LARGO_CADENA + " caracteres + '$')",
                    "COPIAR_CAD PROC",
                    "    PUSH AX",
                    "    PUSH CX",
                    "    PUSH SI",
                    "    PUSH DI",
                    "    MOV CX, " + LARGO_CADENA,
                    "COPC_SIGUIENTE:",
                    "    MOV AL, [SI]",
                    "    CMP AL, '$'",
                    "    JE COPC_FIN",
                    "    MOV [DI], AL",
                    "    INC SI",
                    "    INC DI",
                    "    LOOP COPC_SIGUIENTE",
                    "COPC_FIN:",
                    "    MOV BYTE PTR [DI], '$'",
                    "    POP DI",
                    "    POP SI",
                    "    POP CX",
                    "    POP AX",
                    "    RET",
                    "COPIAR_CAD ENDP");
            case "COMPARAR_CAD": return String.join("\n",
                    "; Compara las cadenas de SI y DI como compareTo de Java:",
                    "; AX = -1 (SI < DI), 0 (iguales) o 1 (SI > DI); un prefijo es menor",
                    "COMPARAR_CAD PROC",
                    "    PUSH BX",
                    "    PUSH SI",
                    "    PUSH DI",
                    "COMC_SIGUIENTE:",
                    "    MOV AL, [SI]",
                    "    MOV BL, [DI]",
                    "    CMP AL, '$'",
                    "    JE COMC_FIN_PRIMERA",
                    "    CMP BL, '$'",
                    "    JE COMC_MAYOR            ; la segunda termino antes",
                    "    CMP AL, BL",
                    "    JB COMC_MENOR",
                    "    JA COMC_MAYOR",
                    "    INC SI",
                    "    INC DI",
                    "    JMP COMC_SIGUIENTE",
                    "COMC_FIN_PRIMERA:",
                    "    CMP BL, '$'",
                    "    JE COMC_IGUAL",
                    "COMC_MENOR:",
                    "    MOV AX, -1",
                    "    JMP COMC_SALIR",
                    "COMC_IGUAL:",
                    "    MOV AX, 0",
                    "    JMP COMC_SALIR",
                    "COMC_MAYOR:",
                    "    MOV AX, 1",
                    "COMC_SALIR:",
                    "    POP DI",
                    "    POP SI",
                    "    POP BX",
                    "    RET",
                    "COMPARAR_CAD ENDP");
            case "ERROR_DIV0": return String.join("\n",
                    "; Division entre cero: mismo mensaje que el Ejecutor y fin del programa",
                    "ERROR_DIV0:",
                    "    LEA DX, MSG_DIV0",
                    "    CALL PONER_CAD",
                    "    CALL NUEVA_LINEA",
                    "    LEA DX, MSG_DETENIDA",
                    "    CALL PONER_CAD",
                    "    CALL NUEVA_LINEA",
                    "    JMP DESPEDIDA");
            case "LEER_LINEA": return String.join("\n",
                    "; Lee una linea del teclado en BUF_LECTURA ([maximo][leidos][caracteres])",
                    "; con eco dentro del marco: Enter termina, retroceso borra el ultimo",
                    "; caracter (aunque haya quedado al final de la fila anterior) y nunca",
                    "; el mensaje. Las demas teclas de control y las extendidas se ignoran.",
                    "LEER_LINEA PROC",
                    "    PUSH AX",
                    "    PUSH CX",
                    "    PUSH SI",
                    "    LEA SI, BUF_LECTURA",
                    "    ADD SI, 2                ; SI = donde va el siguiente caracter",
                    "    XOR CX, CX               ; CX = caracteres leidos",
                    "LLIN_TECLA:",
                    "    MOV AH, 08h              ; lee una tecla sin eco",
                    "    INT 21h",
                    "    CMP AL, 0",
                    "    JNE LLIN_NORMAL",
                    "    MOV AH, 08h              ; tecla extendida: descarta su codigo",
                    "    INT 21h",
                    "    JMP LLIN_TECLA",
                    "LLIN_NORMAL:",
                    "    CMP AL, 13",
                    "    JNE LLIN_NO_ENTER",
                    "    JMP LLIN_ENTER",
                    "LLIN_NO_ENTER:",
                    "    CMP AL, 8",
                    "    JNE LLIN_NO_RETROCESO",
                    "    JMP LLIN_RETROCESO",
                    "LLIN_NO_RETROCESO:",
                    "    CMP AL, ' '",
                    "    JB LLIN_TECLA            ; otra tecla de control",
                    "    CMP CX, " + LARGO_CADENA,
                    "    JAE LLIN_TECLA           ; bufer lleno",
                    "    MOV [SI], AL",
                    "    INC SI",
                    "    INC CX",
                    "    CALL PONER_CAR           ; eco dentro del marco",
                    "    JMP LLIN_TECLA",
                    "LLIN_RETROCESO:",
                    "    CMP CX, 0",
                    "    JNE LLIN_BORRA",
                    "    JMP LLIN_TECLA           ; no hay nada que borrar",
                    "LLIN_BORRA:",
                    "    DEC SI",
                    "    DEC CX",
                    "    CMP COL_ACT, " + COL_IZQ,
                    "    JA LLIN_MISMA_FILA",
                    "    DEC FILA_ACT             ; el caracter quedo al final de la fila anterior",
                    "    MOV COL_ACT, " + (COL_DER + 1),
                    "LLIN_MISMA_FILA:",
                    "    DEC COL_ACT",
                    "    MOV AL, ' '",
                    "    CALL PONER_CAR           ; borra el caracter en pantalla",
                    "    DEC COL_ACT",
                    "    JMP LLIN_TECLA",
                    "LLIN_ENTER:",
                    "    LEA SI, BUF_LECTURA",
                    "    MOV [SI+1], CL           ; leidos (a lo sumo " + LARGO_CADENA + ")",
                    "    POP SI",
                    "    POP CX",
                    "    POP AX",
                    "    RET",
                    "LEER_LINEA ENDP");
            case "PONER_CAD": return String.join("\n",
                    "; Escribe dentro del marco la cadena (terminada en '$') que apunta DX",
                    "PONER_CAD PROC",
                    "    PUSH AX",
                    "    PUSH SI",
                    "    MOV SI, DX",
                    "PONS_SIGUIENTE:",
                    "    MOV AL, [SI]",
                    "    CMP AL, '$'",
                    "    JE PONS_FIN",
                    "    CALL PONER_CAR",
                    "    INC SI",
                    "    JMP PONS_SIGUIENTE",
                    "PONS_FIN:",
                    "    POP SI",
                    "    POP AX",
                    "    RET",
                    "PONER_CAD ENDP");
            case "PONER_CAR": return String.join("\n",
                    "; Escribe el caracter de AL en (FILA_ACT, COL_ACT) y avanza la columna.",
                    "; Si la fila ya esta llena, la linea se parte dentro del marco.",
                    "PONER_CAR PROC",
                    "    PUSH AX",
                    "    PUSH BX",
                    "    PUSH DX",
                    "    CMP COL_ACT, " + COL_DER,
                    "    JBE PONC_CABE",
                    "    CALL NUEVA_LINEA         ; no cabe: sigue en la siguiente fila",
                    "PONC_CABE:",
                    "    MOV DL, AL               ; DL = caracter",
                    "    MOV AH, 02h              ; INT 10h/02h: mover el cursor",
                    "    MOV BH, 0",
                    "    PUSH DX",
                    "    MOV DH, FILA_ACT",
                    "    MOV DL, COL_ACT",
                    "    INT 10h",
                    "    POP DX",
                    "    MOV AH, 02h              ; INT 21h/02h: escribir DL",
                    "    INT 21h",
                    "    INC COL_ACT",
                    "    POP DX",
                    "    POP BX",
                    "    POP AX",
                    "    RET",
                    "PONER_CAR ENDP");
            case "NUEVA_LINEA": return String.join("\n",
                    "; Pasa a la siguiente fila dentro del marco. En la ultima fila interna",
                    "; desplaza una fila hacia arriba solo el interior (INT 10h/06h), sin",
                    "; tocar el borde.",
                    "NUEVA_LINEA PROC",
                    "    PUSH AX",
                    "    PUSH BX",
                    "    PUSH CX",
                    "    PUSH DX",
                    "    MOV COL_ACT, " + COL_IZQ,
                    "    CMP FILA_ACT, " + FILA_INF,
                    "    JAE NUEL_DESPLAZA",
                    "    INC FILA_ACT",
                    "    JMP NUEL_FIN",
                    "NUEL_DESPLAZA:",
                    "    MOV AH, 06h              ; desplazar ventana hacia arriba",
                    "    MOV AL, 1                ; una fila",
                    "    MOV BH, 07h              ; atributo de la fila nueva (gris sobre negro)",
                    "    MOV CH, " + FILA_SUP + "                ; esquina superior izquierda del interior",
                    "    MOV CL, " + COL_IZQ,
                    "    MOV DH, " + FILA_INF + "               ; esquina inferior derecha del interior",
                    "    MOV DL, " + COL_DER,
                    "    INT 10h",
                    "NUEL_FIN:",
                    "    POP DX",
                    "    POP CX",
                    "    POP BX",
                    "    POP AX",
                    "    RET",
                    "NUEVA_LINEA ENDP");
            default: throw new IllegalArgumentException("Rutina desconocida: " + nombre);
        }
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  REPORTE progfte.cob: código objeto comentado + tabla de costos
    // ══════════════════════════════════════════════════════════════════════════

    // Costo total del mismo programa con la fusión al revés (para comparar)
    private int costoConFusion(boolean fusion) {
        if (fusion == fusionActiva) return costoTotal();
        GeneradorCodigoObjeto otro = new GeneradorCodigoObjeto();
        otro.setFusion(fusion);
        otro.setEmu8086(emu8086);
        otro.generar(codigo, tablaSimbolos);
        return otro.costoTotal();
    }

    public String aTextoReporte() {
        StringBuilder sb = new StringBuilder();
        String sep = "=".repeat(110) + "\n";
        String div = "-".repeat(110) + "\n";
        String fila = " %-28s | %-30s | %5s | %s%n";

        sb.append(sep);
        sb.append("  GENERACION DE CODIGO OBJETO 8086 (emu8086) — LENGUAJE RAFI\n");
        sb.append("  Archivo: progfte.cob   (ensamblador: progfte.asm + ").append(ARCHIVO_LIBRERIA).append(")\n");
        sb.append(sep).append("\n");

        sb.append("  Fusion relacional + ifFalse : ").append(fusionActiva
                ? "ACTIVA (desactivar con: java Main -fusion)" : "DESACTIVADA (argumento -fusion)").append("\n");
        sb.append("  Cuadruplos fusionados       : ").append(fusionados.size()).append("\n\n");

        sb.append("  Modelo de costos (Aho, pag. 515):\n");
        sb.append("    costo = 1 por instruccion + 1 por cada operando en memoria o constante\n");
        sb.append("    (inmediato, o direccion destino de un salto o CALL). Los registros no suman.\n");
        sb.append("    Ej.: MOV AX, v_y = 2   ADD AX, BX = 1   MOV v_x, AX = 2   JMP L1 = 2   etiqueta = 0\n\n");
        sb.append("  Registros: AX = R1 y BX = R2 del Aho; DX lo usan IMUL/IDIV (DX:AX); SI/DI apuntan a\n");
        sb.append("  cadenas. Seleccion tipo getReg (Aho 8.6): descriptores de registro por bloque basico\n");
        sb.append("  evitan recargar un valor que ya esta en AX/BX; se vacian en cada etiqueta.\n\n");

        // ── Datos ──
        sb.append(sep).append("  SEGMENTO DE DATOS\n").append(sep);
        sb.append(String.format(" %-20s | %-14s | %-10s | %s%n", "NOMBRE RAFI", "NOMBRE ASM", "TIPO", "DEFINICION"));
        sb.append(div);
        for (Map.Entry<String, String[]> e : tablaSimbolos.entrySet()) {
            String tipo = e.getValue()[0];
            sb.append(String.format(" %-20s | %-14s | %-10s | %s%n", e.getKey(), nombresAsm.get(e.getKey()), tipo,
                    tipo.equals("cadena") ? "DB " + (LARGO_CADENA + 1) + " DUP('$')" : "DW 0"));
        }
        for (String t : temporales) {
            sb.append(String.format(" %-20s | %-14s | %-10s | %s%n", t, nombresAsm.get(t), "temporal", "DW 0"));
        }
        for (Map.Entry<String, String> e : literales.entrySet()) {
            sb.append(String.format(" %-20s | %-14s | %-10s | %s%n", abreviar(e.getKey(), 20), e.getValue(),
                    "literal", "DB '...', '$'"));
        }
        sb.append("\n");

        // ── Código objeto comentado + tabla de costos ──
        sb.append(sep).append("  CODIGO OBJETO Y TABLA DE COSTOS (cada cuadruplo seguido de sus instrucciones)\n").append(sep);
        for (Traduccion t : traducciones) {
            sb.append(String.format("(%d) %s%n", t.indice, t.cuadruplo.aTresDirecciones().trim()));
            if (t.instrucciones.isEmpty()) sb.append("     (no genera instrucciones)\n");
            else {
                sb.append(String.format(fila, "INSTRUCCION", "DESARROLLO", "COSTO", "DESCRIPCION"));
                for (Instruccion ins : t.instrucciones) {
                    switch (ins.clase) {
                        case ETIQUETA:
                            sb.append(String.format(fila, ins.texto + ":", "", "0", ins.descripcion));
                            break;
                        case NOTA:
                            sb.append("   * ").append(ins.texto).append("\n");
                            break;
                        default:
                            sb.append(String.format(fila, ins.texto, abreviar(ins.desarrollo, 30),
                                    ins.costo, ins.descripcion));
                    }
                }
            }
            sb.append(String.format("     Costo del cuadruplo: %d%n%n", t.costo()));
        }

        // ── Resumen por cuádruplo ──
        sb.append(sep).append("  RESUMEN DE COSTOS POR CUADRUPLO\n").append(sep);
        sb.append(String.format(" %-4s | %-40s | %-13s | %s%n", "No.", "CUADRUPLO", "INSTRUCCIONES", "COSTO"));
        sb.append(div);
        for (Traduccion t : traducciones) {
            sb.append(String.format(" %-4d | %-40s | %-13d | %d%n", t.indice,
                    abreviar(t.cuadruplo.aTresDirecciones().trim(), 40), t.numInstrucciones(), t.costo()));
        }
        sb.append(div);
        sb.append(String.format("  Total de cuadruplos        : %d%n", traducciones.size()));
        sb.append(String.format("  Total de instrucciones     : %d%n", totalInstrucciones()));
        sb.append(String.format("  COSTO TOTAL DEL PROGRAMA   : %d%n", costoTotal()));
        int con = costoConFusion(true), sin = costoConFusion(false);
        sb.append(String.format("  Costo con fusion           : %d%n", con));
        sb.append(String.format("  Costo sin fusion           : %d   (ahorro de la fusion: %d)%n%n", sin, sin - con));

        // ── Rutinas de apoyo ──
        Set<String> usadas = rutinasUsadas();
        sb.append(sep).append("  RUTINAS DE APOYO (costo estatico, aparte del costo del programa)\n").append(sep);
        if (usadas.isEmpty()) sb.append("  El programa no usa rutinas de apoyo.\n");
        int totalRutinas = 0;
        for (String r : usadas) {
            List<String> ins = instruccionesRutina(r);
            int c = 0;
            for (String i : ins) c += costo(i);
            totalRutinas += c;
            sb.append(String.format("  %-13s %3d instrucciones, costo %4d   %s%n", r, ins.size(), c, descripcionRutina(r)));
        }
        if (!usadas.isEmpty()) {
            sb.append(String.format("  Costo estatico de las rutinas: %d%n%n", totalRutinas));
            for (String r : usadas) {
                sb.append(div).append("  ").append(r).append("\n").append(div);
                for (String i : instruccionesRutina(r)) sb.append(String.format("   %-28s  costo %d%n", i, costo(i)));
            }
        }
        sb.append("\n");

        // ── Advertencias y notas ──
        sb.append(sep).append("  ADVERTENCIAS\n").append(sep);
        if (advertencias.isEmpty()) sb.append("  Sin advertencias.\n");
        for (String a : advertencias) sb.append("  - ").append(a).append("\n");
        sb.append("\n");
        sb.append(sep).append("  DIFERENCIAS CON EL EJECUTOR (Java)\n").append(sep);
        sb.append("  - Enteros: Java usa int de 32 bits; el 8086 registros de 16 bits (-32768 a 32767).\n");
        sb.append("    Un resultado mayor a 32767 o menor a -32768 da la vuelta (p. ej. 32767 + 1 = -32768),\n");
        sb.append("    asi que los programas que se salen de ese rango imprimen otra cosa que el Ejecutor.\n");
        sb.append("  - -32768 / -1 desborda IDIV y el 8086 lanza la interrupcion 0 (error de division).\n");
        sb.append("  - leerdig: un numero fuera de rango se acepta pero da la vuelta a 16 bits.\n");
        sb.append("  - Cadenas: maximo ").append(LARGO_CADENA).append(" caracteres; terminan en '$', que no puede\n");
        sb.append("    imprimirse dentro de una cadena. Las comparaciones usan los bytes CP437 (igual que\n");
        sb.append("    compareTo de Java para texto ASCII).\n");
        return sb.toString();
    }

    private static String abreviar(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }

    public String resumenConsola() {
        StringBuilder sb = new StringBuilder();
        sb.append("=== CODIGO OBJETO 8086 (emu8086) ===\n");
        sb.append(String.format("  Cuadruplos traducidos : %d%n", traducciones.size()));
        sb.append(String.format("  Instrucciones         : %d%n", totalInstrucciones()));
        sb.append(String.format("  Costo total (Aho)     : %d%n", costoTotal()));
        sb.append(String.format("  Fusion rel.+ifFalse   : %s (%d fusionados)%n",
                fusionActiva ? "activa" : "desactivada", fusionados.size()));
        Set<String> usadas = rutinasUsadas();
        sb.append("  Rutinas de apoyo      : ").append(usadas.isEmpty() ? "ninguna" : String.join(", ", usadas)).append("\n");
        if (!advertencias.isEmpty()) {
            sb.append("  Advertencias          : ").append(advertencias.size()).append(" (ver progfte.cob)\n");
        }
        return sb.toString();
    }

    // Revisión estática del .asm generado (ver VerificadorAsm)
    public List<String> verificar() {
        String libreria = null;
        try {
            libreria = Files.readString(RUTA_LIBRERIA);
        } catch (IOException e) {
            return List.of("No se pudo leer " + RUTA_LIBRERIA + " para conocer las macros");
        }
        return new VerificadorAsm().verificar(asm, libreria);
    }

    // ── Archivos ──────────────────────────────────────────────────────────────
    // Escribe el .asm y copia MACROS.LIB junto a él (JWasm y emu8086 buscan
    // el include en la carpeta del archivo fuente).
    public void escribirAsm(Path rutaAsm) throws IOException {
        // En CP437: si algún comentario trae acentos, DOS los muestra bien
        Files.writeString(rutaAsm, asm, CP437);
        Path carpeta = rutaAsm.toAbsolutePath().getParent();
        Files.copy(RUTA_LIBRERIA, carpeta.resolve(ARCHIVO_LIBRERIA), StandardCopyOption.REPLACE_EXISTING);
    }
}

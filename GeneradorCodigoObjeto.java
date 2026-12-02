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
// genera ensamblador 8086 de 16 bits para emu8086 (sintaxis MASM):
//
//   #make_exe#                    → el botón "compile" de emu8086 genera un .exe
//   include 'librerias.lib'       → macros cls, marco, centrar, getche, muestra...
//   DATOS SEGMENT  ...            → variables, temporales y cadenas
//   PILA SEGMENT STACK ...
//   CODIGO SEGMENT ...            → presentación, programa, salida y rutinas
//
// Solo se llama si todas las fases anteriores terminaron sin errores.
public class GeneradorCodigoObjeto {

    public static final String ARCHIVO_LIBRERIA = "librerias.lib";
    public static final Path RUTA_LIBRERIA = Path.of("recursos", ARCHIVO_LIBRERIA);

    // emu8086 muestra el texto con la página de códigos 437 (DOS): los acentos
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
        sb.append("#make_exe#\n\n");
        sb.append("; ").append("=".repeat(70)).append("\n");
        sb.append(";  Codigo objeto 8086 generado por el compilador RAFI (Unidad 4)\n");
        sb.append(";  Ensamblar con emu8086: requiere ").append(ARCHIVO_LIBRERIA)
          .append(" en la misma carpeta\n");
        sb.append("; ").append("=".repeat(70)).append("\n\n");
        sb.append("include '").append(ARCHIVO_LIBRERIA).append("'\n\n");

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
        sb.append(declaracion("MSG_SALIR", cadenaDB("Presiona una tecla para salir..."), null));
        sb.append(declaracion("SALTO", "DB 13, 10, '$'", null));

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
                    advertencias.add("La cadena " + e.getKey() + " contiene '$': al imprimirse con INT 21h/09h"
                            + " se corta en ese caracter");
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

        generarDespedida(sb);
        sb.append("FIN_PROG:\n");
        sb.append("    MOV AH, 4Ch\n");
        sb.append("    INT 21h\n\n");

        sb.append("CODIGO ENDS\n");
        sb.append("END INICIO\n");
    }

    // Pantalla inicial con las macros de librerias.lib
    private void generarPresentacion(StringBuilder sb) {
        sb.append("    ; --- Presentacion (macros de ").append(ARCHIVO_LIBRERIA).append(") ---\n");
        sb.append("    cls\n");
        sb.append("    marco 5, 2, 70, 20\n");
        for (int i = 0; i < PRESENTACION.length; i++) {
            sb.append("    centrar ").append(FILAS_PRESENTACION[i]).append(", PRES_").append(i + 1).append("\n");
        }
        sb.append("    getche\n");
        sb.append("    cls\n\n");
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

    // Antes de terminar: "Presiona una tecla para salir..." centrado en la fila
    // donde quedó el cursor, para que la salida no desaparezca al cerrar el .exe
    private void generarDespedida(StringBuilder sb) {
        sb.append("    ; --- Fin: esperar una tecla antes de salir ---\n");
        sb.append("    muestra SALTO\n");
        sb.append("    MOV AH, 03h          ; leer posicion del cursor: DH = fila\n");
        sb.append("    MOV BH, 00h\n");
        sb.append("    INT 10h\n");
        sb.append("    centrar DH, MSG_SALIR\n");
        sb.append("    getche\n");
    }

    // ── Archivos ──────────────────────────────────────────────────────────────
    // Escribe el .asm y copia librerias.lib junto a él (emu8086 busca el
    // include en la carpeta del archivo fuente).
    public void escribirAsm(Path rutaAsm) throws IOException {
        // En CP437: si algún comentario trae acentos, emu8086 los muestra bien
        Files.writeString(rutaAsm, asm, CP437);
        Path carpeta = rutaAsm.toAbsolutePath().getParent();
        Files.copy(RUTA_LIBRERIA, carpeta.resolve(ARCHIVO_LIBRERIA), StandardCopyOption.REPLACE_EXISTING);
    }
}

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
        recolectarDatos();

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
        for (int n : numerosTemp) {
            String t = "t" + n;
            temporales.add(t);
            nombresAsm.put(t, nombreUnico(t));
        }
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

    // Código traducido de los cuádruplos (etapas siguientes)
    private void generarPrograma(StringBuilder sb) {
        sb.append("    ; (traduccion de ").append(codigo.size()).append(" cuadruplos pendiente)\n\n");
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

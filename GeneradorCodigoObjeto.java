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

    private List<Cuadruplo> codigo = new ArrayList<>();
    private Map<String, String[]> tablaSimbolos = new LinkedHashMap<>();
    private String asm = "";

    // ── Punto de entrada ──────────────────────────────────────────────────────
    public String generar(List<Cuadruplo> codigo, Map<String, String[]> tablaSimbolos) {
        this.codigo = codigo;
        this.tablaSimbolos = tablaSimbolos;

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

    // ── Segmento de datos ─────────────────────────────────────────────────────
    private void generarSegmentoDatos(StringBuilder sb) {
        sb.append("DATOS SEGMENT\n");
        sb.append("    ; --- Textos de la presentacion ---\n");
        for (int i = 0; i < PRESENTACION.length; i++) {
            sb.append(declaracion("PRES_" + (i + 1), cadenaDB(PRESENTACION[i])));
        }
        sb.append(declaracion("MSG_SALIR", cadenaDB("Presiona una tecla para salir...")));
        sb.append(declaracion("SALTO", "DB 13, 10, '$'"));
        sb.append("DATOS ENDS\n\n");
    }

    private static String declaracion(String nombre, String definicion) {
        return String.format("    %-12s %s%n", nombre, definicion);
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

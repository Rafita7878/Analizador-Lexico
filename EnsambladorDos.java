import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

// EnsambladorDos.java
// Fase 9 — Ensamblado y enlazado: convierte el .asm en un .EXE de DOS con
// JWasm dentro de DOSBox. También lo usa pruebas/Pruebas.java (opción -dos).
//
// JWasm es un ensamblador libre compatible con MASM (herramientas/dos/README.md).
// Con la opción -mz ENSAMBLA Y ENLAZA EN UN SOLO PASO: escribe directamente un
// ejecutable DOS en formato MZ, sin .OBJ intermedio ni enlazador aparte. Por eso
// no se usa el LINK de Microsoft (en DOSBox pide DOSXNT.EXE) y todo tiene que
// resolverse dentro del mismo módulo: nada de EXTRN; las macros entran con
// "include MACROS.LIB" y las rutinas de apoyo van en el propio .asm.
//
// Detalles de DOSBox que conviene recordar:
//   - Un .BAT lanzado con -c sin CALL no regresa al AUTOEXEC, así que un
//     -c "exit" posterior nunca se ejecutaría: se usa -c "CALL COMPILA.BAT".
//   - DOS usa nombres 8.3 (MACROS.LIB, PROGFTE.ASM, ENSAM.TXT, P01.ASM...).
//   - El resumen final de JWasm ("0 errors") no es confiable (lo dice aunque
//     no haya podido abrir el include): el resultado se decide por las líneas
//     "ARCHIVO(n) : Error ..." y porque exista el .EXE.
public class EnsambladorDos {

    public static final Path RUTA_JWASM = Path.of("herramientas", "dos", "JWASMR.EXE");
    public static final String ARCHIVO_JWASM = "JWASMR.EXE";
    public static final String COMANDO_DOSBOX = "dosbox";

    // Los .BAT y los textos que lee DOS van en la página de códigos 437
    private static final Charset CP437 = Charset.forName("IBM437");

    // Mensajes de JWasm: "PROGFTE.ASM(12) : Error A2209: ..." o "Fatal error A1000: ..."
    private static final Pattern ERROR = Pattern.compile("(?i).*\\b(error|fatal)\\b.*\\bA\\d{4}\\b.*");
    private static final Pattern ADVERTENCIA = Pattern.compile("(?i).*\\bwarning\\b.*\\bA\\d{4}\\b.*");

    // Lo que JWasm dejó en el archivo de salida redirigido (ENSAM.TXT)
    public static class Resultado {
        public final List<String> errores = new ArrayList<>();
        public final List<String> advertencias = new ArrayList<>();
        public final List<String> salida = new ArrayList<>();
        public boolean hayArchivoSalida;
        public boolean exeGenerado;

        public boolean correcto() { return hayArchivoSalida && errores.isEmpty() && exeGenerado; }
    }

    // ── Herramientas necesarias ───────────────────────────────────────────────
    // Devuelve null si están JWASMR.EXE y dosbox, o un mensaje de qué falta.
    public static String herramientaFaltante() {
        if (!Files.isRegularFile(RUTA_JWASM)) {
            return "falta " + RUTA_JWASM + " (ensamblador JWasm); ver herramientas/dos/README.md";
        }
        if (buscarEnPath(COMANDO_DOSBOX) == null) {
            return "no se encontro '" + COMANDO_DOSBOX + "' en el PATH; instala DOSBox"
                    + " (p. ej. dosbox-staging) o compila con -sinDos";
        }
        return null;
    }

    private static Path buscarEnPath(String comando) {
        String path = System.getenv("PATH");
        if (path == null) return null;
        for (String dir : path.split(Pattern.quote(File.pathSeparator))) {
            if (dir.isEmpty()) continue;
            for (String ext : new String[] { "", ".exe" }) {
                Path p = Path.of(dir, comando + ext);
                if (Files.isRegularFile(p) && Files.isExecutable(p)) return p;
            }
        }
        return null;
    }

    // ── Carpeta de trabajo ────────────────────────────────────────────────────
    // Copia JWASMR.EXE y MACROS.LIB a 'carpeta' (la que se monta como C:).
    public static void prepararCarpeta(Path carpeta) throws IOException {
        Files.createDirectories(carpeta);
        Files.copy(RUTA_JWASM, carpeta.resolve(ARCHIVO_JWASM), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(GeneradorCodigoObjeto.RUTA_LIBRERIA, carpeta.resolve(GeneradorCodigoObjeto.ARCHIVO_LIBRERIA),
                StandardCopyOption.REPLACE_EXISTING);
    }

    // Escribe un .BAT con fin de línea CR/LF, como lo espera DOS
    public static void escribirBat(Path archivo, List<String> lineas) throws IOException {
        Files.writeString(archivo, String.join("\r\n", lineas) + "\r\n", CP437);
    }

    // Comando de JWasm para un .asm; la salida queda en 'salida' (ENSAM.TXT).
    // -mz: ensambla y enlaza en un solo paso (ver el comentario de la clase).
    public static String comandoJwasm(String asm, String salida) {
        return "jwasmr -mz " + asm + " > " + salida;
    }

    // ── DOSBox ────────────────────────────────────────────────────────────────
    // Monta 'carpeta' como C: y ejecuta 'bat' con CALL; luego sale.
    //   sinVentana = false → DOSBox normal (con la configuración del usuario):
    //                        se ve la presentación y se puede usar el programa.
    //                        Espera sin límite de tiempo.
    //   sinVentana = true  → solo para pruebas: driver SDL "offscreen", sin
    //                        configuración del usuario ni sonido. Si pasa de
    //                        'limiteSegundos' se cierra y devuelve false.
    // La bitácora de DOSBox queda en carpeta/dosbox.log.
    public static boolean lanzarDosBox(Path carpeta, String bat, boolean sinVentana, long limiteSegundos)
            throws IOException, InterruptedException {
        Path abs = carpeta.toAbsolutePath().normalize();
        List<String> cmd = new ArrayList<>();
        cmd.add(COMANDO_DOSBOX);
        if (sinVentana) {
            cmd.addAll(List.of("--noprimaryconf", "--nolocalconf",
                    "--set", "output=surface", "--set", "mixer:nosound=true"));
        }
        cmd.addAll(List.of("-c", "mount c \"" + abs + "\"", "-c", "c:", "-c", "CALL " + bat, "-c", "exit"));

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(abs.toFile());
        pb.redirectErrorStream(true);
        pb.redirectOutput(abs.resolve("dosbox.log").toFile());
        pb.redirectInput(ProcessBuilder.Redirect.PIPE);
        if (sinVentana) {
            // "dummy" no sirve: dosbox-staging aborta porque no tiene OpenGL
            pb.environment().put("SDL_VIDEODRIVER", "offscreen");
            pb.environment().put("SDL_AUDIODRIVER", "dummy");
        }
        Process p = pb.start();
        p.getOutputStream().close();
        if (!sinVentana) {
            p.waitFor();
            return true;
        }
        if (p.waitFor(limiteSegundos, TimeUnit.SECONDS)) return true;
        p.destroyForcibly();
        p.waitFor(5, TimeUnit.SECONDS);
        return false;
    }

    // ── Resultado de JWasm ────────────────────────────────────────────────────
    public static Resultado leerResultado(Path salidaJwasm, Path exe) throws IOException {
        Resultado r = new Resultado();
        r.exeGenerado = Files.isRegularFile(exe);
        if (!Files.isRegularFile(salidaJwasm)) return r;
        r.hayArchivoSalida = true;
        for (String l : new String(Files.readAllBytes(salidaJwasm), CP437).split("\r?\n")) {
            String linea = l.strip();
            if (linea.isEmpty()) continue;
            r.salida.add(linea);
            if (ERROR.matcher(linea).matches()) r.errores.add(linea);
            else if (ADVERTENCIA.matcher(linea).matches()) r.advertencias.add(linea);
        }
        return r;
    }
}

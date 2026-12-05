import java.util.*;

// ReporteFases.java
// Resultado de cada fase del compilador, para el reporte final de Main
// (Nota 1 del profesor: todas las fases corren en un solo proceso).
//
// Cada fase queda en uno de tres estados:
//   EXITO         → mensaje de éxito
//   ERRORES       → lista de errores con su renglón/token para corregirlos
//   NO_EJECUTADA  → una fase anterior falló
// En cuanto una fase registra errores, las siguientes se marcan como
// "no ejecutada por errores previos".
public class ReporteFases {

    public enum Estado { EXITO, ERRORES, NO_EJECUTADA }

    private static class Fase {
        final String nombre;
        final Estado estado;
        final String mensaje;
        final List<String> detalles;
        final boolean deCompilacion;   // un error de ejecución no detiene ni invalida la compilación

        Fase(String nombre, Estado estado, String mensaje, List<String> detalles, boolean deCompilacion) {
            this.nombre = nombre;
            this.estado = estado;
            this.mensaje = mensaje;
            this.detalles = detalles;
            this.deCompilacion = deCompilacion;
        }
    }

    private final List<Fase> fases = new ArrayList<>();

    public void exito(String fase, String mensaje) {
        fases.add(new Fase(fase, Estado.EXITO, mensaje, List.of(), true));
    }

    // Si la lista de errores está vacía, se registra como éxito con 'mensajeExito'
    public void resultado(String fase, List<String> errores, String mensajeExito) {
        if (errores.isEmpty()) exito(fase, mensajeExito);
        else fases.add(new Fase(fase, Estado.ERRORES, errores.size() + " error(es)", new ArrayList<>(errores), true));
    }

    // Error del programa al ejecutarse (p. ej. división entre cero con divisor
    // variable): se reporta, pero la compilación sigue siendo correcta.
    public void errorEjecucion(String fase, String detalle) {
        fases.add(new Fase(fase, Estado.ERRORES, "El programa se detuvo con un error de ejecucion",
                List.of(detalle), false));
    }

    public void noEjecutada(String fase) {
        noEjecutada(fase, "No ejecutada por errores previos");
    }

    // No ejecutada por otro motivo (p. ej. falta DOSBox o se pidió -sinDos)
    public void noEjecutada(String fase, String motivo) {
        fases.add(new Fase(fase, Estado.NO_EJECUTADA, motivo, List.of(), true));
    }

    // ¿Alguna fase de compilación registrada hasta ahora falló?
    public boolean hayErrores() {
        for (Fase f : fases) if (f.estado == Estado.ERRORES && f.deCompilacion) return true;
        return false;
    }

    // Registra la fase si las anteriores no fallaron; si fallaron, la marca
    // como no ejecutada. Devuelve true si la fase debe ejecutarse.
    public boolean puedeEjecutar(String fase) {
        if (!hayErrores()) return true;
        noEjecutada(fase);
        return false;
    }

    public String aTexto() {
        StringBuilder sb = new StringBuilder();
        String sep = "=".repeat(65) + "\n";
        sb.append(sep).append("  REPORTE POR FASE — COMPILADOR RAFI\n").append(sep);
        for (Fase f : fases) {
            String marca;
            switch (f.estado) {
                case EXITO:   marca = "[ OK ]"; break;
                case ERRORES: marca = "[ERROR]"; break;
                default:      marca = "[ -- ]"; break;
            }
            sb.append(String.format(" %-7s %-22s %s%n", marca, f.nombre, f.mensaje));
            for (String d : f.detalles) sb.append("           - ").append(d).append("\n");
        }
        sb.append(sep);
        sb.append(hayErrores()
                ? "  Compilacion con errores: corrige los marcados con [ERROR] y vuelve a compilar.\n"
                : "  Compilacion exitosa: todas las fases terminaron sin errores.\n");
        sb.append(sep);
        return sb.toString();
    }
}

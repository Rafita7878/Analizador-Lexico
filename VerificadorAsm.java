import java.util.*;

// VerificadorAsm.java
// Unidad 4 — Revisión estática del progfte.asm generado (sin ensamblarlo):
//
//   - Encabezado: include de MACROS.LIB (con comillas solo si hay #make_exe#
//     de emu8086; sin ellas para JWasm), END con etiqueta de inicio
//   - Segmentos (SEGMENT/ENDS) y procedimientos (PROC/ENDP) balanceados
//   - Ninguna etiqueta, variable o procedimiento definido dos veces
//     (sin distinguir mayúsculas, como MASM)
//   - Todo destino de salto/CALL es una etiqueta o PROC definido
//   - Todo símbolo usado como operando (o argumento de macro) está declarado
//   - Solo mnemónicos conocidos o macros de la librería
//   - Saltos condicionales cortos: el destino debe quedar a lo sumo a
//     MAX_INSTRUCCIONES_CORTO instrucciones (a 6 bytes por instrucción como
//     máximo, eso cabe en los ±128 bytes del 8086)
public class VerificadorAsm {

    private static final int MAX_INSTRUCCIONES_CORTO = 20;

    private static final Set<String> REGISTROS = Set.of(
            "AX", "BX", "CX", "DX", "SI", "DI", "SP", "BP",
            "AH", "AL", "BH", "BL", "CH", "CL", "DH", "DL", "CS", "DS", "ES", "SS");

    private static final Set<String> SALTOS_CONDICIONALES = Set.of(
            "JE", "JNE", "JZ", "JNZ", "JL", "JLE", "JG", "JGE", "JB", "JBE", "JA", "JAE",
            "JNL", "JNG", "JNB", "JNA", "JC", "JNC", "JS", "JNS", "JO", "JNO", "JCXZ", "LOOP");

    private static final Set<String> MNEMONICOS = Set.of(
            "MOV", "ADD", "SUB", "IMUL", "MUL", "IDIV", "DIV", "CWD", "NEG", "INC", "DEC",
            "CMP", "AND", "OR", "XOR", "NOT", "SHR", "SHL", "LEA", "PUSH", "POP",
            "JMP", "CALL", "RET", "INT", "CLD", "REP", "MOVSB", "NOP");

    // Palabras que pueden aparecer dentro de un operando y no son símbolos
    private static final Set<String> PALABRAS_OPERANDO = Set.of("BYTE", "WORD", "PTR", "OFFSET", "DUP");

    private final List<String> errores = new ArrayList<>();
    private final Set<String> macros = new HashSet<>();

    // 'libreria' es el texto de MACROS.LIB (para conocer las macros); puede ser null
    public List<String> verificar(String asm, String libreria) {
        errores.clear();
        macros.clear();
        if (libreria != null) {
            for (String l : libreria.split("\n")) {
                String[] p = quitarComentario(l).trim().split("\\s+");
                if (p.length >= 2 && p[1].equalsIgnoreCase("MACRO")) macros.add(p[0].toUpperCase());
            }
        }

        List<String> lineas = new ArrayList<>();
        for (String l : asm.split("\n")) lineas.add(quitarComentario(l).trim());

        // ── Encabezado y cierre ──
        // Con #make_exe# (modo emu8086) el include va entre comillas; sin él es
        // para JWasm, que tomaría las comillas como parte del nombre del archivo.
        boolean modoEmu = !lineas.isEmpty() && lineas.get(0).equals("#make_exe#");
        String includeEsperado = modoEmu
                ? "include '" + GeneradorCodigoObjeto.ARCHIVO_LIBRERIA + "'"
                : "include " + GeneradorCodigoObjeto.ARCHIVO_LIBRERIA;
        boolean hayInclude = false;
        for (int i = 0; i < lineas.size(); i++) {
            if (lineas.get(i).toLowerCase().startsWith("include ")) {
                hayInclude = true;
                if (!lineas.get(i).equalsIgnoreCase(includeEsperado)) {
                    error(i + 1, "el include debe ser exactamente: " + includeEsperado);
                }
            }
        }
        if (!hayInclude) error(0, "falta el include de la libreria de macros");

        // ── Primera pasada: definiciones ──
        Map<String, Integer> definidos = new HashMap<>();   // símbolo (mayúsculas) → línea
        Set<String> etiquetasCodigo = new HashSet<>();
        Set<String> segmentos = new HashSet<>();
        Deque<String> pilaSegmentos = new ArrayDeque<>();
        Deque<String> pilaProcs = new ArrayDeque<>();
        Map<String, Integer> indiceInstruccion = new HashMap<>(); // etiqueta → nº de instrucción
        String etiquetaInicio = null;
        int numInstruccion = 0;

        for (int i = 0; i < lineas.size(); i++) {
            String l = lineas.get(i);
            int n = i + 1;
            if (l.isEmpty() || l.startsWith("#") || l.toLowerCase().startsWith("include ")) continue;
            String[] p = l.split("\\s+");
            String p0 = p[0].toUpperCase();

            if (p.length >= 2 && p[1].equalsIgnoreCase("SEGMENT")) {
                pilaSegmentos.push(p0);
                segmentos.add(p0);
                definir(definidos, p0, n);
            } else if (p.length >= 2 && p[1].equalsIgnoreCase("ENDS")) {
                if (pilaSegmentos.isEmpty() || !pilaSegmentos.peek().equals(p0)) error(n, "ENDS sin SEGMENT: " + p[0]);
                else pilaSegmentos.pop();
            } else if (p.length >= 2 && p[1].equalsIgnoreCase("PROC")) {
                pilaProcs.push(p0);
                definir(definidos, p0, n);
                etiquetasCodigo.add(p0);
                indiceInstruccion.put(p0, numInstruccion);
            } else if (p.length >= 2 && p[1].equalsIgnoreCase("ENDP")) {
                if (pilaProcs.isEmpty() || !pilaProcs.peek().equals(p0)) error(n, "ENDP sin PROC: " + p[0]);
                else pilaProcs.pop();
            } else if (l.endsWith(":") && p.length == 1) {
                String et = p0.substring(0, p0.length() - 1);
                definir(definidos, et, n);
                etiquetasCodigo.add(et);
                indiceInstruccion.put(et, numInstruccion);
            } else if (p.length >= 2 && (p[1].equalsIgnoreCase("DB") || p[1].equalsIgnoreCase("DW"))) {
                definir(definidos, p0, n);
            } else if (p0.equals("END")) {
                if (p.length >= 2) etiquetaInicio = p[1].toUpperCase();
            } else if (p0.equals("ASSUME") || p0.equals("DB") || p0.equals("DW")) {
                // sin definiciones
            } else {
                numInstruccion++;
            }
        }
        if (!pilaSegmentos.isEmpty()) error(0, "segmento sin cerrar: " + pilaSegmentos.peek());
        if (!pilaProcs.isEmpty()) error(0, "procedimiento sin ENDP: " + pilaProcs.peek());
        if (etiquetaInicio == null) error(0, "falta END <etiqueta de inicio>");
        else if (!etiquetasCodigo.contains(etiquetaInicio)) error(0, "la etiqueta de inicio " + etiquetaInicio + " no esta definida");

        // ── Segunda pasada: usos ──
        numInstruccion = 0;
        for (int i = 0; i < lineas.size(); i++) {
            String l = lineas.get(i);
            int n = i + 1;
            if (l.isEmpty() || l.startsWith("#") || l.toLowerCase().startsWith("include ") || l.endsWith(":")) continue;
            String[] p = l.split("\\s+", 2);
            String p0 = p[0].toUpperCase();
            String resto = p.length > 1 ? p[1].trim() : "";
            String[] palabras = l.split("\\s+");
            if (palabras.length >= 2 && Set.of("SEGMENT", "ENDS", "PROC", "ENDP", "DB", "DW")
                    .contains(palabras[1].toUpperCase())) continue;
            if (p0.equals("END") || p0.equals("ASSUME") || p0.equals("DB") || p0.equals("DW")) continue;

            numInstruccion++;
            if (macros.contains(p0)) {
                for (String arg : resto.split(",")) revisarOperando(n, arg.trim(), definidos);
                continue;
            }
            if (!MNEMONICOS.contains(p0) && !SALTOS_CONDICIONALES.contains(p0)) {
                error(n, "instruccion o macro desconocida: " + p[0]);
                continue;
            }
            if (p0.equals("REP")) continue; // REP MOVSB
            if (p0.equals("JMP") || p0.equals("CALL") || SALTOS_CONDICIONALES.contains(p0)) {
                String destino = resto.toUpperCase();
                if (!etiquetasCodigo.contains(destino)) {
                    error(n, p0 + " a una etiqueta no definida: " + resto);
                } else if (SALTOS_CONDICIONALES.contains(p0)) {
                    int distancia = Math.abs(indiceInstruccion.get(destino) - numInstruccion);
                    if (distancia > MAX_INSTRUCCIONES_CORTO) {
                        error(n, p0 + " " + resto + " puede salir del rango corto (+-128 bytes): "
                                + distancia + " instrucciones");
                    }
                }
                continue;
            }
            if (!resto.isEmpty()) {
                for (String op : resto.split(",")) revisarOperando(n, op.trim(), definidos);
            }
        }
        return errores;
    }

    // Revisa que cada identificador del operando esté declarado
    private void revisarOperando(int n, String operando, Map<String, Integer> definidos) {
        if (operando.isEmpty() || operando.startsWith("'")) return;
        for (String token : operando.split("[\\s\\[\\]+\\-*]+")) {
            if (token.isEmpty()) continue;
            String t = token.toUpperCase();
            if (REGISTROS.contains(t) || PALABRAS_OPERANDO.contains(t)) continue;
            if (t.matches("[0-9][0-9A-F]*H?") || t.startsWith("'")) continue; // número o carácter
            if (!definidos.containsKey(t)) error(n, "simbolo no declarado: " + token);
        }
    }

    private void definir(Map<String, Integer> definidos, String simbolo, int linea) {
        Integer previa = definidos.putIfAbsent(simbolo, linea);
        if (previa != null) error(linea, "'" + simbolo + "' ya estaba definido en la linea " + previa);
    }

    private void error(int linea, String mensaje) {
        errores.add((linea > 0 ? "linea " + linea + ": " : "") + mensaje);
    }

    // Quita el comentario ';' que no esté dentro de comillas simples
    private static String quitarComentario(String linea) {
        boolean enComillas = false;
        for (int i = 0; i < linea.length(); i++) {
            char c = linea.charAt(i);
            if (c == '\'') enComillas = !enComillas;
            else if (c == ';' && !enComillas) return linea.substring(0, i);
        }
        return linea;
    }
}

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.util.*;

// Simulador8086.java — solo para las pruebas (no forma parte del compilador).
//
// Ejecuta el progfte.asm que produce GeneradorCodigoObjeto para comprobar que
// el código objeto imprime lo mismo que InterpreteCuadruplos. Simula solo el
// subconjunto del 8086 que genera el compilador:
//
//   MOV ADD SUB IMUL MUL IDIV DIV CWD NEG INC DEC CMP AND OR XOR LEA PUSH POP
//   JMP Jcc LOOP CALL RET CLD REP MOVSB, INT 21h (02h, 08h, 4Ch),
//   INT 10h (02h, 06h)
//
// Registros y memoria de 16 bits con banderas ZF, SF, CF y OF. Las macros de la
// presentación (cls, marco, centrar, getche, gotoxy) no hacen nada; muestra
// imprime. La simulación termina al llegar a DESPEDIDA (lo de después es la
// pantalla de salida) o con INT 21h/4Ch.
//
// Pantalla: una cuadrícula de 80x25 con cursor. INT 10h/02h mueve el cursor,
// INT 10h/06h desplaza una ventana e INT 21h/02h escribe en la celda del cursor
// y lo avanza. Es un error escribir fuera del área interna del marco
// (GeneradorCodigoObjeto.FILA_SUP..FILA_INF x COL_IZQ..COL_DER) o desplazar
// una ventana que no sea exactamente esa área: así las pruebas comprueban que
// la salida nunca pisa el borde.
//
// Líneas lógicas (lo que se compara con el intérprete): cada CALL NUEVA_LINEA
// cierra una línea, salvo cuando la hace PONER_CAR porque la línea no cabe en
// el marco (ese corte solo es visual). INT 21h/08h entrega la entrada carácter
// por carácter: el valor de la fuente de entradas seguido de Enter (13).
//
// La salida se normaliza igual que la del intérprete: se quitan las líneas de
// lectura (mensaje + eco) y el aviso de entero inválido, y el mensaje de
// división entre cero se convierte en "ERROR: <mensaje>".
public class Simulador8086 {

    public static final int LIMITE_PASOS = 20_000_000;
    private static final Charset CP437 = Charset.forName("IBM437");

    // ── Programa ──────────────────────────────────────────────────────────────
    private static class Instr {
        final String mnem;
        final String[] ops;
        final int linea;
        Instr(String mnem, String[] ops, int linea) { this.mnem = mnem; this.ops = ops; this.linea = linea; }
    }

    private final List<Instr> codigo = new ArrayList<>();
    private final Map<String, Integer> etiquetas = new HashMap<>();   // etiqueta → índice de instrucción
    private final Map<String, int[]> datos = new HashMap<>();         // símbolo → {dirección, tamaño}
    private final byte[] mem = new byte[65536];

    // ── Estado ────────────────────────────────────────────────────────────────
    private final Map<String, Integer> reg = new HashMap<>();
    private boolean zf, sf, cf, of;
    private final Deque<Integer> pila = new ArrayDeque<>();
    private final Deque<String> llamadas = new ArrayDeque<>();
    private InterpreteCuadruplos.FuenteEntradas entradas;

    private final List<String> salida = new ArrayList<>();
    private final ByteArrayOutputStream lineaActual = new ByteArrayOutputStream();
    private boolean lineaDeLectura = false;
    private final Deque<Integer> teclas = new ArrayDeque<>();        // pendientes de INT 21h/08h

    // Pantalla de texto 80x25
    private final byte[][] pantalla = new byte[25][80];
    private int filaCursor = 0, colCursor = 0;
    private String error = null;
    private boolean limite = false;
    private long pasos = 0;

    public Simulador8086(String asm) {
        cargar(asm);
    }

    // ── Carga del .asm ────────────────────────────────────────────────────────
    private void cargar(String asm) {
        String segmento = "";
        int dir = 0;
        String[] lineas = asm.split("\n");
        for (int i = 0; i < lineas.length; i++) {
            String l = quitarComentario(lineas[i]).trim();
            if (l.isEmpty() || l.startsWith("#") || l.toLowerCase().startsWith("include")) continue;
            String[] p = l.split("\\s+", 3);
            if (p.length >= 2 && p[1].equalsIgnoreCase("SEGMENT")) { segmento = p[0].toUpperCase(); continue; }
            if (p.length >= 2 && p[1].equalsIgnoreCase("ENDS")) { segmento = ""; continue; }

            if (segmento.equals("DATOS")) {
                String nombre = null, tipo, valores;
                if (p[0].equalsIgnoreCase("DB") || p[0].equalsIgnoreCase("DW")) {
                    tipo = p[0].toUpperCase();
                    valores = l.substring(2).trim();
                } else {
                    nombre = p[0].toUpperCase();
                    tipo = p[1].toUpperCase();
                    valores = p.length > 2 ? p[2] : "";
                }
                int tam = tipo.equals("DB") ? 1 : 2;
                if (nombre != null) datos.put(nombre, new int[]{ dir, tam });
                dir = declarar(dir, tam, valores);
            } else if (segmento.equals("CODIGO")) {
                if (l.endsWith(":")) { etiquetas.put(l.substring(0, l.length() - 1).toUpperCase(), codigo.size()); continue; }
                if (p.length >= 2 && p[1].equalsIgnoreCase("PROC")) { etiquetas.put(p[0].toUpperCase(), codigo.size()); continue; }
                if (p.length >= 2 && p[1].equalsIgnoreCase("ENDP")) continue;
                if (p[0].equalsIgnoreCase("ASSUME")) continue;
                String[] mp = l.split("\\s+", 2);
                String[] ops = mp.length > 1 ? separarOperandos(mp[1]) : new String[0];
                codigo.add(new Instr(mp[0].toUpperCase(), ops, i + 1));
            }
        }
    }

    // Escribe los valores de un DB/DW a partir de 'dir'; devuelve la siguiente dirección
    private int declarar(int dir, int tam, String valores) {
        for (String v : separarOperandos(valores)) {
            v = v.trim();
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(?i)(\\d+)\\s+DUP\\s*\\((.*)\\)").matcher(v);
            if (m.matches()) {
                int n = Integer.parseInt(m.group(1));
                int x = valorConstante(m.group(2).trim());
                for (int k = 0; k < n; k++) dir = escribirDato(dir, tam, x);
            } else if (v.startsWith("'") && v.length() > 3) {
                for (char ch : v.substring(1, v.length() - 1).toCharArray()) dir = escribirDato(dir, 1, ch);
            } else {
                dir = escribirDato(dir, tam, valorConstante(v));
            }
        }
        return dir;
    }

    private int escribirDato(int dir, int tam, int valor) {
        mem[dir & 0xFFFF] = (byte) valor;
        if (tam == 2) mem[(dir + 1) & 0xFFFF] = (byte) (valor >> 8);
        return dir + tam;
    }

    // ── Ejecución ─────────────────────────────────────────────────────────────
    public Simulador8086 ejecutar(InterpreteCuadruplos.FuenteEntradas entradas) {
        this.entradas = entradas;
        for (String r : REG16) reg.put(r, 0);
        Integer pc = etiquetas.get("INICIO");
        Integer despedida = etiquetas.get("DESPEDIDA");
        if (pc == null) throw new IllegalStateException("El .asm no tiene la etiqueta INICIO");
        try {
            while (pc < codigo.size()) {
                if (despedida != null && pc.equals(despedida)) break;
                if (++pasos > LIMITE_PASOS) { limite = true; break; }
                Instr ins = codigo.get(pc);
                Integer salto = ejecutarInstruccion(ins, pc);
                if (salto == null) break;            // INT 21h/4Ch
                pc = salto;
            }
        } catch (ErrorSimulacion e) {
            error = e.getMessage();
        }
        if (lineaActual.size() > 0) terminarLinea();   // texto sin salto de línea final
        return this;
    }

    private static class ErrorSimulacion extends RuntimeException {
        ErrorSimulacion(String m) { super(m); }
    }

    // Ejecuta una instrucción; devuelve el siguiente pc (null para terminar)
    private Integer ejecutarInstruccion(Instr ins, int pc) {
        String[] o = ins.ops;
        switch (ins.mnem) {
            // Macros de la librería
            case "CLS": case "MARCO": case "CENTRAR": case "GETCHE": case "GOTOXY":
                return pc + 1;
            case "MUESTRA":
                imprimirCadena(direccionDe(o[0]));
                return pc + 1;

            case "MOV": {
                int tam = tamano(o[0], o[1]);
                escribir(o[0], leer(o[1], tam), tam);
                return pc + 1;
            }
            case "LEA":
                escribir(o[0], direccionDe(o[1]), 2);
                return pc + 1;
            case "ADD": case "SUB": case "CMP": case "AND": case "OR": case "XOR": {
                int tam = tamano(o[0], o[1]);
                int a = leer(o[0], tam), b = leer(o[1], tam);
                int r = aritmetica(ins.mnem, a, b, tam);
                if (!ins.mnem.equals("CMP")) escribir(o[0], r, tam);
                return pc + 1;
            }
            case "NEG": {
                int tam = tamano(o[0], null);
                int a = leer(o[0], tam);
                int r = aritmetica("SUB", 0, a, tam);
                cf = a != 0;
                escribir(o[0], r, tam);
                return pc + 1;
            }
            case "INC": case "DEC": {
                int tam = tamano(o[0], null);
                boolean cfPrevio = cf;
                int r = aritmetica(ins.mnem.equals("INC") ? "ADD" : "SUB", leer(o[0], tam), 1, tam);
                cf = cfPrevio;
                escribir(o[0], r, tam);
                return pc + 1;
            }
            case "IMUL": case "MUL": {
                int b = leer(o[0], 2), a = reg.get("AX");
                long r = ins.mnem.equals("IMUL") ? (long) (short) a * (short) b : (long) a * b;
                reg.put("AX", (int) (r & 0xFFFF));
                reg.put("DX", (int) ((r >> 16) & 0xFFFF));
                return pc + 1;
            }
            case "IDIV": case "DIV": {
                int divisor = leer(o[0], 2);
                long dividendo = ((long) reg.get("DX") << 16) | reg.get("AX");
                long q, r;
                if (ins.mnem.equals("IDIV")) {
                    if ((short) divisor == 0) throw new ErrorSimulacion("INT 0: division entre cero (linea " + ins.linea + ")");
                    int dd = (int) dividendo;
                    q = dd / (short) divisor;
                    r = dd % (short) divisor;
                    if (q < -32768 || q > 32767) throw new ErrorSimulacion("INT 0: desbordamiento de IDIV (linea " + ins.linea + ")");
                } else {
                    if (divisor == 0) throw new ErrorSimulacion("INT 0: division entre cero (linea " + ins.linea + ")");
                    q = dividendo / divisor;
                    r = dividendo % divisor;
                    if (q > 0xFFFF) throw new ErrorSimulacion("INT 0: desbordamiento de DIV (linea " + ins.linea + ")");
                }
                reg.put("AX", (int) (q & 0xFFFF));
                reg.put("DX", (int) (r & 0xFFFF));
                return pc + 1;
            }
            case "CWD":
                reg.put("DX", (reg.get("AX") & 0x8000) != 0 ? 0xFFFF : 0);
                return pc + 1;
            case "PUSH":
                pila.push(leer(o[0], 2));
                return pc + 1;
            case "POP":
                escribir(o[0], pila.pop(), 2);
                return pc + 1;
            case "CLD":
                return pc + 1;
            case "REP": // REP MOVSB
                while (reg.get("CX") != 0) {
                    mem[reg.get("DI")] = mem[reg.get("SI")];
                    reg.put("SI", (reg.get("SI") + 1) & 0xFFFF);
                    reg.put("DI", (reg.get("DI") + 1) & 0xFFFF);
                    reg.put("CX", reg.get("CX") - 1);
                }
                return pc + 1;
            case "JMP":
                return destino(o[0]);
            case "LOOP": {
                int cx = (reg.get("CX") - 1) & 0xFFFF;
                reg.put("CX", cx);
                return cx != 0 ? destino(o[0]) : pc + 1;
            }
            case "CALL":
                // Salto de línea lógico: NUEVA_LINEA llamada por cualquiera salvo PONER_CAR
                if (o[0].equalsIgnoreCase("NUEVA_LINEA") && !"PONER_CAR".equals(llamadas.peek())) terminarLinea();
                pila.push(pc + 1);
                llamadas.push(o[0].toUpperCase());
                return destino(o[0]);
            case "RET":
                if (!llamadas.isEmpty()) llamadas.pop();
                return pila.pop();
            case "INT":
                return interrupcion(valorConstante(o[0]), pc);
            default:
                if (ins.mnem.startsWith("J")) return condicion(ins.mnem) ? destino(o[0]) : pc + 1;
                throw new ErrorSimulacion("Instruccion no simulada: " + ins.mnem + " (linea " + ins.linea + ")");
        }
    }

    private boolean condicion(String j) {
        switch (j) {
            case "JE":  case "JZ":  return zf;
            case "JNE": case "JNZ": return !zf;
            case "JL":  return sf != of;
            case "JGE": return sf == of;
            case "JLE": return zf || sf != of;
            case "JG":  return !zf && sf == of;
            case "JB":  return cf;
            case "JAE": return !cf;
            case "JBE": return cf || zf;
            case "JA":  return !cf && !zf;
            default: throw new ErrorSimulacion("Salto no simulado: " + j);
        }
    }

    // Suma/resta/lógicas con banderas, en 8 o 16 bits
    private int aritmetica(String op, int a, int b, int tam) {
        int mascara = tam == 1 ? 0xFF : 0xFFFF, signo = tam == 1 ? 0x80 : 0x8000;
        int r;
        switch (op) {
            case "ADD":
                r = (a + b) & mascara;
                cf = (a + b) > mascara;
                of = ((~(a ^ b)) & (a ^ r) & signo) != 0;
                break;
            case "SUB": case "CMP":
                r = (a - b) & mascara;
                cf = a < b;
                of = ((a ^ b) & (a ^ r) & signo) != 0;
                break;
            case "AND": r = a & b; cf = of = false; break;
            case "OR":  r = a | b; cf = of = false; break;
            default:    r = a ^ b; cf = of = false; break; // XOR
        }
        zf = r == 0;
        sf = (r & signo) != 0;
        return r;
    }

    private Integer interrupcion(int n, int pc) {
        int ax = reg.get("AX"), bx = reg.get("BX"), cx = reg.get("CX"), dx = reg.get("DX");
        int ah = (ax >> 8) & 0xFF;
        if (n == 0x10) {
            switch (ah) {
                case 0x02:   // mover el cursor a DH, DL (página BH)
                    if ((bx >> 8) != 0) throw new ErrorSimulacion("INT 10h/02h con pagina " + (bx >> 8));
                    filaCursor = (dx >> 8) & 0xFF;
                    colCursor = dx & 0xFF;
                    return pc + 1;
                case 0x06:   // desplazar hacia arriba AL filas la ventana CH,CL - DH,DL
                    desplazar(ax & 0xFF, (cx >> 8) & 0xFF, cx & 0xFF, (dx >> 8) & 0xFF, dx & 0xFF);
                    return pc + 1;
                default: throw new ErrorSimulacion("INT 10h, AH=" + Integer.toHexString(ah) + " no simulada");
            }
        }
        if (n != 0x21) throw new ErrorSimulacion("INT " + n + " no simulada");
        switch (ah) {
            case 0x02: escribirEnPantalla(dx & 0xFF); return pc + 1;
            case 0x08: reg.put("AX", (ax & 0xFF00) | leerTecla()); return pc + 1;
            case 0x4C: return null;
            default: throw new ErrorSimulacion("INT 21h, AH=" + Integer.toHexString(ah) + " no simulada");
        }
    }

    // INT 21h/02h: el carácter va en la celda del cursor, que debe estar dentro del marco
    private void escribirEnPantalla(int b) {
        if (filaCursor < GeneradorCodigoObjeto.FILA_SUP || filaCursor > GeneradorCodigoObjeto.FILA_INF
                || colCursor < GeneradorCodigoObjeto.COL_IZQ || colCursor > GeneradorCodigoObjeto.COL_DER) {
            throw new ErrorSimulacion("escritura fuera del marco en fila " + filaCursor + ", columna " + colCursor);
        }
        pantalla[filaCursor][colCursor] = (byte) b;
        colCursor++;
        if (lineaDeLectura) return;   // eco del teclado: no es salida del programa
        emitirByte(b);
    }

    // INT 10h/06h: solo se permite desplazar el área interna del marco, una fila
    private void desplazar(int filas, int f1, int c1, int f2, int c2) {
        if (filas != 1 || f1 != GeneradorCodigoObjeto.FILA_SUP || c1 != GeneradorCodigoObjeto.COL_IZQ
                || f2 != GeneradorCodigoObjeto.FILA_INF || c2 != GeneradorCodigoObjeto.COL_DER) {
            throw new ErrorSimulacion("INT 10h/06h fuera del interior del marco: " + filas + " fila(s), ("
                    + f1 + "," + c1 + ")-(" + f2 + "," + c2 + ")");
        }
        for (int f = f1; f < f2; f++) System.arraycopy(pantalla[f + 1], c1, pantalla[f], c1, c2 - c1 + 1);
        Arrays.fill(pantalla[f2], c1, c2 + 1, (byte) ' ');
    }

    // INT 21h/08h: siguiente tecla; al acabarse, toma otro valor de las entradas + Enter
    private int leerTecla() {
        if (teclas.isEmpty()) {
            boolean entero = llamadas.contains("LEER_DIG");
            for (byte b : entradas.siguiente(entero).getBytes(CP437)) teclas.add(b & 0xFF);
            teclas.add(13);
        }
        // Desde la primera tecla hasta el salto de línea, la línea es mensaje + eco
        lineaDeLectura = true;
        return teclas.poll();
    }

    // Solo para la macro muestra (no se usa en el programa traducido)
    private void imprimirCadena(int dir) {
        for (int k = dir; (mem[k & 0xFFFF] & 0xFF) != '$'; k++) emitirByte(mem[k & 0xFFFF] & 0xFF);
    }

    private void emitirByte(int b) {
        if (b == 13) return;
        if (b == 10) { terminarLinea(); return; }
        lineaActual.write(b);
    }

    private void terminarLinea() {
        String l = new String(lineaActual.toByteArray(), CP437);
        lineaActual.reset();
        if (lineaDeLectura) { lineaDeLectura = false; return; }
        if (l.equals("  Eso no es un número entero válido, intenta de nuevo.")) return;
        if (l.equals("Ejecución detenida.")) return;
        String prefijo = "Error en tiempo de ejecución: ";
        if (l.startsWith(prefijo)) { error = l.substring(prefijo.length()); return; }
        salida.add(l);
    }

    // ── Operandos ─────────────────────────────────────────────────────────────
    // DS/ES solo se cargan al inicio (un solo segmento de datos): se guardan sin efecto
    private static final Set<String> REG16 = Set.of("AX", "BX", "CX", "DX", "SI", "DI", "DS", "ES");
    private static final Set<String> REG8 = Set.of("AH", "AL", "BH", "BL", "CH", "CL", "DH", "DL");

    private int tamano(String a, String b) {
        for (String s : new String[]{ a, b }) {
            if (s == null) continue;
            String u = s.toUpperCase();
            if (REG16.contains(u)) return 2;
            if (REG8.contains(u)) return 1;
            if (u.startsWith("BYTE PTR")) return 1;
            if (u.startsWith("WORD PTR")) return 2;
            if (datos.containsKey(u)) return datos.get(u)[1];
        }
        throw new ErrorSimulacion("No se puede deducir el tamano de: " + a + ", " + b);
    }

    private int leer(String s, int tam) {
        String u = s.toUpperCase().trim();
        if (REG16.contains(u)) return reg.get(u);
        if (REG8.contains(u)) {
            int v = reg.get(u.charAt(0) + "X");
            return u.charAt(1) == 'H' ? (v >> 8) & 0xFF : v & 0xFF;
        }
        Integer dir = direccionMemoria(u);
        if (dir != null) {
            int v = mem[dir & 0xFFFF] & 0xFF;
            if (tam == 2) v |= (mem[(dir + 1) & 0xFFFF] & 0xFF) << 8;
            return v;
        }
        return valorConstante(s.trim()) & (tam == 1 ? 0xFF : 0xFFFF);
    }

    private void escribir(String s, int valor, int tam) {
        String u = s.toUpperCase().trim();
        if (REG16.contains(u)) { reg.put(u, valor & 0xFFFF); return; }
        if (REG8.contains(u)) {
            String x = u.charAt(0) + "X";
            int v = reg.get(x);
            v = u.charAt(1) == 'H' ? (v & 0x00FF) | ((valor & 0xFF) << 8) : (v & 0xFF00) | (valor & 0xFF);
            reg.put(x, v);
            return;
        }
        Integer dir = direccionMemoria(u);
        if (dir == null) throw new ErrorSimulacion("Destino no escribible: " + s);
        mem[dir & 0xFFFF] = (byte) valor;
        if (tam == 2) mem[(dir + 1) & 0xFFFF] = (byte) (valor >> 8);
    }

    // Dirección de un operando de memoria (símbolo, [SI], [SI+1], BYTE PTR [DI]); null si no lo es
    private Integer direccionMemoria(String u) {
        u = u.replace("BYTE PTR", "").replace("WORD PTR", "").trim();
        if (datos.containsKey(u)) return datos.get(u)[0];
        if (u.startsWith("[") && u.endsWith("]")) {
            int total = 0;
            for (String parte : u.substring(1, u.length() - 1).split("\\+")) {
                parte = parte.trim();
                total += REG16.contains(parte) ? reg.get(parte) : valorConstante(parte);
            }
            return total & 0xFFFF;
        }
        return null;
    }

    private int direccionDe(String simbolo) {
        int[] d = datos.get(simbolo.toUpperCase().trim());
        if (d == null) throw new ErrorSimulacion("Simbolo no declarado: " + simbolo);
        return d[0];
    }

    private int destino(String etiqueta) {
        Integer d = etiquetas.get(etiqueta.toUpperCase().trim());
        if (d == null) throw new ErrorSimulacion("Etiqueta no definida: " + etiqueta);
        return d;
    }

    private int valorConstante(String s) {
        s = s.trim();
        if (s.equalsIgnoreCase("DATOS")) return 0;
        if (s.length() == 3 && s.startsWith("'") && s.endsWith("'")) return s.charAt(1);
        if (s.matches("(?i)[0-9][0-9A-F]*H")) return Integer.parseInt(s.substring(0, s.length() - 1), 16);
        if (s.matches("-?\\d+")) return Integer.parseInt(s);
        throw new ErrorSimulacion("Constante no reconocida: " + s);
    }

    // Separa por comas que no estén dentro de comillas simples
    private static String[] separarOperandos(String s) {
        List<String> r = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        boolean comillas = false;
        for (char c : s.toCharArray()) {
            if (c == '\'') comillas = !comillas;
            if (c == ',' && !comillas) { r.add(sb.toString().trim()); sb.setLength(0); }
            else sb.append(c);
        }
        if (sb.length() > 0) r.add(sb.toString().trim());
        return r.toArray(new String[0]);
    }

    private static String quitarComentario(String linea) {
        boolean comillas = false;
        for (int i = 0; i < linea.length(); i++) {
            char c = linea.charAt(i);
            if (c == '\'') comillas = !comillas;
            else if (c == ';' && !comillas) return linea.substring(0, i);
        }
        return linea;
    }

    // ── Resultado comparable con InterpreteCuadruplos.Resultado.observable() ──
    public List<String> observable() {
        List<String> r = new ArrayList<>(salida);
        if (error != null) r.add("ERROR: " + error);
        if (limite) r.add("LIMITE DE " + LIMITE_PASOS + " PASOS ALCANZADO");
        return r;
    }

    public long getPasos() { return pasos; }
}


// Main.java
/*
 *Clase principal del analizador léxico, responsable de:
 * coordinar todas las etapas de analisis en el siguiente orden
 * 1. Lee el archivo fuente progfte.txt
 * 2. Genera el archivo depurado progfte.dep
 * 3. Analiza el código fuente y genera la lista de tokens
 * 4. Construye la tabla de símbolos con las variables declaradas
 * 5. Genera el archivo de tabla de símbolos progfte.tab
 * 6. Genera el archivo completo de tokens progfte.tok
 * 7. Muestra el resultado en consola
 * 8. Analisis sintactico (progfte.ast) y semantico (progfte.sem)
 * 9. Genera el codigo intermedio: codigo de tres direcciones y cuadruplos (progfte.ci)
 * 10. Optimiza el codigo intermedio (progfte.opt)
 * 11. Genera el codigo objeto 8086 para emu8086 (progfte.asm) y su tabla de costos (progfte.cob)
 * 12. Ejecuta el programa
 * 13. Reporte por fase: exito, errores (renglon/token) o "no ejecutada por errores previos"
 */
import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Scanner;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;

public class Main {

    public static void main(String[] args) {

        // ── Rutas de archivos ────────────────────────────────────────────────
        String rutaArchivo = "progfte.txt";// archivo fuente original
        String rutaDepurado = "progfte.dep";// archivo fuente depurado (sin comentarios ni espacios innecesarios)
        String rutaTabla = "progfte.tab";// archivo con la tabla de símbolos (variables declaradas)
        String rutaTokens = "progfte.tok";// archivo completo con tabla de símbolos + lista de tokens + resumen +
        // erroresk";// archivo completo con tabla de símbolos + lista de tokens + resumen +
        // errores
        String rutaCodigoIntermedio = "progfte.ci";// CAMBIO: codigo de tres direcciones + tabla de cuadruplos
        String rutaOptimizado = "progfte.opt";// Unidad 3: codigo optimizado, bitacora y metricas
        String rutaEntradas = "progfte.in";// Unidad 3: entradas opcionales para verificar la optimizacion
        String rutaAsm = "progfte.asm";// Unidad 4: codigo objeto 8086 para emu8086
        String rutaCob = "progfte.cob";// Unidad 4: codigo objeto comentado + tabla de costos

        // Scanner compartido: se usa más adelante SOLO cuando la ejecución
        // real del programa (Ejecutor) llegue a un leerdig/leercad y necesite
        // preguntarle algo al usuari

        // Scanner compartido: se usa más adelante SOLO cuando la ejecución
        // real del programa (Ejecutor) llegue a un leerdig/leercad y necesite
        // preguntarle algo al usuario por teclado.
        Scanner teclado = new Scanner(System.in);

        // ── Leer el archivo fuente ───────────────────────────────────────────
        // Si el archivo no existe o no se puede leer, se muestra un mensaje de error y
        // se detiene la ejecución
        String codigoFuente;
        try {
            codigoFuente = Files.readString(Path.of(rutaArchivo));
        } catch (IOException e) {
            System.out.println("ERROR: No se pudo leer el archivo '" + rutaArchivo + "'");
            System.out.println("Verifica que el archivo existe y está en la carpeta correcta.");
            return;
        }

        // ── Generar archivo depurado .dep ────────────────────────────────────
        // Se llama a depurar() antes del análisis para limpiar el código fuente.
        // El archivo .dep es el programa sin comentarios, espacios múltiples
        // ni líneas vacías — la versión lista para las fases siguientes.
        String codigoDepurado = depurar(codigoFuente);
        try {
            Files.writeString(Path.of(rutaDepurado), codigoDepurado);
            System.out.println("Archivo depurado generado  : " + rutaDepurado);
        } catch (IOException e) {
            System.out.println("ERROR: No se pudo escribir el archivo '" + rutaDepurado + "'");
        }

        // ── Analizar el código fuente ────────────────────────────────────────
        // AnalizadorLexico.analizar() recorre el código carácter a carácter
        // y devuelve una lista de objetos Token con toda la información
        // de cada unidad léxica reconocida: nombre, tipo, lexema, línea y ref.
        AnalizadorLexico alex = new AnalizadorLexico();
        List<Token> tokens = alex.analizar(codigoFuente);

        // ── Construir tabla de símbolos ──────────────────────────────────────
        // Se recorre la lista de tokens buscando el patrón de declaración:
        // DECL → TIPO → ID, ID, ID ; → hasta encontrar INICIO.
        // Cada variable encontrada se registra con su tipo, valor inicial y línea.
        Map<String, String[]> tablaSimbolos = construirTablaSimbolos(tokens);

        // ── Generar archivo .tab ─────────────────────────────────────────────
        // Contiene únicamente las variables declaradas en la sección decl,
        // con su número de referencia (REF=300 para todos los identificadores).
        String contenidoTabla = generarContenidoTabla(tablaSimbolos);
        try {
            Files.writeString(Path.of(rutaTabla), contenidoTabla);
            System.out.println("Tabla de símbolos generada : " + rutaTabla);
        } catch (IOException e) {
            System.out.println("ERROR: No se pudo escribir el archivo '" + rutaTabla + "'");
        }

        // ── Generar archivo .tok (tabla de símbolos + lista de tokens) ───────
        // se llama al metodo generarArchivoTok() que construye el contenido completo
        // del archivo .tok
        // incluyendo la tabla de símbolos, la lista de tokens con formato detallado, un
        // resumen por categoría y los errores léxicos encontrados.
        String contenidoTok = generarArchivoTok(tablaSimbolos, tokens, alex.getErrores());
        try {
            Files.writeString(Path.of(rutaTokens), contenidoTok);
            System.out.println("Archivo de tokens generado : " + rutaTokens);
        } catch (IOException e) {
            System.out.println("ERROR: No se pudo escribir el archivo '" + rutaTokens + "'");
        }

        // ── Reporte por fase (Nota 1 del profesor) ───────────────────────────────
        // Todas las fases corren en este mismo proceso. Si una fase falla, las
        // siguientes se reportan como "no ejecutada por errores previos".
        ReporteFases reporte = new ReporteFases();
        reporte.resultado("Lexico", alex.getErrores(), "Sin errores lexicos (" + tokens.size() + " tokens)");

        // ── Ejecutar el analizador sintáctico — SOLO si no hay errores léxicos ──
        AnalizadorSintactico sint = null;
        NodoArbol arbol = null;
        if (reporte.puedeEjecutar("Sintactico")) {
            sint = new AnalizadorSintactico(tokens, tablaSimbolos);
            arbol = sint.analizar();
            List<ErrorSintactico> erroresSint = sint.getErrores();

            // ── Árbol SOLO si no hay errores sintácticos ──────────────────────────
            if (!sint.tieneErrores()) {
                try {
                    Files.writeString(Path.of("progfte.ast"), arbol.aTexto(""));
                    System.out.println("Arbol generado: progfte.ast");
                } catch (IOException e) {
                    System.out.println("ERROR: No se pudo escribir el arbol");
                }
            } else {
                System.out.println("\n=== ARBOL NO GENERADO — el programa contiene errores sintacticos ===");
            }

            System.out.println("\n=== ERRORES SINTACTICOS ===");
            if (erroresSint.isEmpty()) {
                System.out.println("Sin errores sintacticos.");
            } else {
                erroresSint.forEach(System.out::println);
            }
            List<String> textos = new ArrayList<>();
            erroresSint.forEach(e -> textos.add(e.toString()));
            reporte.resultado("Sintactico", textos, "Sin errores sintacticos (arbol en progfte.ast)");
        } else {
            System.out.println("\n=== ANALISIS SINTACTICO NO REALIZADO — corrige primero los errores lexicos (progfte.tok) ===");
        }

        // ── Ejecutar el analizador semántico — SOLO si las fases previas pasaron ──
        // El semántico recorre el mismo árbol (arbol) que ya construyó el sintáctico
        // y construye su propia tabla de símbolos a partir del AST (ver
        // AnalizadorSemantico.verificarDeclaraciones), en vez de reutilizar
        // tablaSimbolos, para poder detectar variables declaradas dos veces
        // como un error semántico real, con línea y columna.
        AnalizadorSemantico sem = new AnalizadorSemantico();
        StringBuilder sbSem = new StringBuilder();
        sbSem.append("=".repeat(65)).append("\n");
        sbSem.append("  ANALIZADOR SEMANTICO — LENGUAJE RAFI\n");
        sbSem.append("=".repeat(65)).append("\n\n");
        System.out.println("\n=== ERRORES SEMANTICOS ===");
        if (reporte.puedeEjecutar("Semantico")) {
            sem.analizar(arbol);
            List<ErrorSemantico> erroresSem = sem.getErrores();
            if (erroresSem.isEmpty()) {
                System.out.println("Sin errores semanticos.");
                sbSem.append("Sin errores semanticos. El programa es semánticamente correcto.\n");
            } else {
                erroresSem.forEach(System.out::println);
                for (ErrorSemantico e : erroresSem) sbSem.append(e.toString()).append("\n");
            }
            List<String> textos = new ArrayList<>();
            erroresSem.forEach(e -> textos.add(e.toString()));
            reporte.resultado("Semantico", textos, "Sin errores semanticos (progfte.sem)");
        } else {
            System.out.println("No se ejecutó el análisis semántico — corrige primero los errores anteriores.");
            sbSem.append("No se ejecutó el análisis semántico — hay errores léxicos o sintácticos previos.\n");
        }
        try {
            Files.writeString(Path.of("progfte.sem"), sbSem.toString());
            System.out.println("Archivo semántico generado : progfte.sem");
        } catch (IOException e) {
            System.out.println("ERROR: No se pudo escribir el archivo 'progfte.sem'");
        }
        boolean programaValido = !reporte.hayErrores(); // léxico, sintáctico y semántico correctos

        // ── CAMBIO: Generar código intermedio — SOLO si no hay errores previos ──
        // Recorre el mismo AST y produce el código de tres direcciones y la
        // tabla de cuádruplos en progfte.ci. Se hace ANTES de ejecutar para que
        // no dependa de lo que el usuario teclee.
        GeneradorCodigoIntermedio gen = null;
        if (reporte.puedeEjecutar("Codigo intermedio")) {
            gen = new GeneradorCodigoIntermedio();
            gen.generar(arbol);
            String contenidoCI = gen.aTexto();
            System.out.println("\n" + contenidoCI);
            try {
                Files.writeString(Path.of(rutaCodigoIntermedio), contenidoCI);
                System.out.println("Codigo intermedio generado : " + rutaCodigoIntermedio);
                reporte.exito("Codigo intermedio", gen.getCuadruplos().size() + " cuadruplos (" + rutaCodigoIntermedio + ")");
            } catch (IOException e) {
                reporte.resultado("Codigo intermedio",
                        List.of("No se pudo escribir el archivo '" + rutaCodigoIntermedio + "'"), "");
            }
        } else {
            System.out.println("\n=== CODIGO INTERMEDIO NO GENERADO — corrige los errores anteriores primero ===");
        }

        // ── Unidad 3: Optimización de código (progfte.opt) ──────────────────────
        // Trabaja sobre una copia de los cuádruplos; la lista original queda intacta.
        // Argumentos: -nombrePasada desactiva una pasada, -todas desactiva todas.
        // -fusion y -emu8086 son de la Unidad 4 (código objeto); el resto va al optimizador.
        List<String> argsOpt = new ArrayList<>();
        boolean fusion = true;
        boolean emu8086 = false;
        for (String a : args) {
            if (a.equals("-fusion")) fusion = false;
            else if (a.equals("-emu8086")) emu8086 = true;
            else argsOpt.add(a);
        }
        Optimizador opt = new Optimizador();
        if (reporte.puedeEjecutar("Optimizacion")) {
            opt.configurar(argsOpt.toArray(new String[0])).forEach(System.out::println);
            opt.optimizar(gen.getCuadruplos(), sem.getTablaSimbolos());
            // Entradas para verificar: progfte.in (un valor por línea) si existe,
            // si no, vectores automáticos de respaldo.
            List<String> entradasPrueba = null;
            try {
                if (Files.exists(Path.of(rutaEntradas))) entradasPrueba = Files.readAllLines(Path.of(rutaEntradas));
            } catch (IOException e) {
                System.out.println("ADVERTENCIA: No se pudo leer '" + rutaEntradas + "', se usan vectores automaticos");
            }
            opt.verificar(entradasPrueba);
            String contenidoOpt = opt.aTexto();
            System.out.println("\n" + opt.resumenConsola());
            List<String> erroresOpt = new ArrayList<>();
            try {
                Files.writeString(Path.of(rutaOptimizado), contenidoOpt);
                System.out.println("Codigo optimizado generado : " + rutaOptimizado
                        + " (bloques, variables vivas y bitacora completa)");
            } catch (IOException e) {
                erroresOpt.add("No se pudo escribir el archivo '" + rutaOptimizado + "'");
            }
            if (!opt.verificacionCorrecta()) {
                erroresOpt.add("La verificacion encontro diferencias entre el codigo original y el optimizado"
                        + " (ver " + rutaOptimizado + "); prueba desactivando pasadas, p. ej. -todas");
            }
            reporte.resultado("Optimizacion", erroresOpt,
                    gen.getCuadruplos().size() + " -> " + opt.getOptimizado().size()
                            + " cuadruplos, verificacion correcta (" + rutaOptimizado + ")");
        }

        // ── Unidad 4: Código objeto 8086 (progfte.asm + progfte.cob) ────────────
        // Parte de los cuádruplos YA optimizados. Si no se genera, se borran los
        // .asm/.cob de una compilación anterior para no ensamblar uno viejo.
        boolean asmGenerado = false;
        if (reporte.puedeEjecutar("Codigo objeto")) {
            List<String> erroresObj = new ArrayList<>();
            GeneradorCodigoObjeto gco = new GeneradorCodigoObjeto();
            gco.setFusion(fusion);
            gco.setEmu8086(emu8086);   // #make_exe# + include con comillas, para abrirlo en emu8086
            try {
                gco.generar(opt.getOptimizado(), sem.getTablaSimbolos());
                System.out.println("\n" + gco.resumenConsola());
                List<String> erroresAsm = gco.verificar();
                System.out.println(erroresAsm.isEmpty()
                        ? "  Verificacion del .asm   : correcta (etiquetas y simbolos definidos)"
                        : "  Verificacion del .asm   : " + erroresAsm.size() + " problema(s)");
                erroresAsm.forEach(e -> System.out.println("    " + e));
                for (String e : erroresAsm) erroresObj.add("progfte.asm, " + e);

                gco.escribirAsm(Path.of(rutaAsm));
                asmGenerado = true;
                System.out.println("Codigo objeto generado     : " + rutaAsm
                        + " (+ copia de " + GeneradorCodigoObjeto.ARCHIVO_LIBRERIA + ")");
                Files.writeString(Path.of(rutaCob), gco.aTextoReporte());
                System.out.println("Reporte de codigo objeto   : " + rutaCob + " (tabla de costos completa)");
            } catch (IOException e) {
                erroresObj.add("No se pudo escribir '" + rutaAsm + "', '" + rutaCob
                        + "' o copiar la libreria: " + e.getMessage());
            } catch (IllegalStateException e) {
                erroresObj.add("No se pudo traducir: " + e.getMessage());
            }
            reporte.resultado("Codigo objeto", erroresObj,
                    gco.totalInstrucciones() + " instrucciones 8086, costo " + gco.costoTotal()
                            + ", fusion " + (fusion ? "activa" : "desactivada") + " (" + rutaAsm + ", " + rutaCob + ")");
        }
        if (!asmGenerado) {
            try {
                Files.deleteIfExists(Path.of(rutaAsm));
                Files.deleteIfExists(Path.of(rutaCob));
            } catch (IOException e) {
                System.out.println("ADVERTENCIA: No se pudo borrar el " + rutaAsm + " anterior");
            }
        }

        // ── Ejecutar el programa de verdad — SOLO si el programa es válido ─────
        // (léxico, sintáctico y semántico sin errores). Aquí es donde
        // leerdig/leercad realmente le preguntan al usuario por teclado.
        if (programaValido) {
            System.out.println("\n=== EJECUCION DEL PROGRAMA ===");
            Ejecutor ejecutor = new Ejecutor(sem.getTablaSimbolos(), teclado);
            try {
                ejecutor.ejecutar(arbol);
                reporte.exito("Ejecucion", "El programa termino normalmente");
            } catch (ErrorEjecucion ee) {
                // Error que solo puede detectarse en tiempo real (ej. división entre
                // cero cuyo divisor es una variable) — se detiene la ejecución de
                // forma controlada, sin que el programa truene con un stack trace.
                System.out.println("\n" + ee);
                System.out.println("Ejecución detenida.");
                reporte.errorEjecucion("Ejecucion", ee.toString());
            }
        } else {
            System.out.println("\n=== EJECUCION NO REALIZADA — corrige los errores anteriores primero ===");
            reporte.noEjecutada("Ejecucion");
        }

        System.out.println("\n" + reporte.aTexto());
    }

    // GENERAR CONTENIDO DEL ARCHIVO .tok
    /*
     * Genera el contenido completo del archivo progfte.tok con el siguiente
     * formato:
     * ── Encabezado con título y nombre del archivo
     * ── Lista de tokens encontrados con formato tabular:
     * Num | Token | Lexema | Referencia | Linea
     * ── Resumen por categoría de tokens (no implementado en esta versión)
     * ── Sección de errores léxicos encontrados durante el análisis
     * El método recibe la tabla de símbolos, la lista de tokens y la lista de
     * errores léxicos para incluir toda esta información en el archivo .tok.
     */
    private static String generarArchivoTok(Map<String, String[]> tabla,
                                            List<Token> tokens,
                                            List<String> errores) {
        StringBuilder sb = new StringBuilder();
        String separador = "=".repeat(65) + "\n";
        String divisor = "-".repeat(65) + "\n";

        // ── Encabezado del archivo ───────────────────────────────────────────────
        sb.append(separador);
        sb.append("  ANALIZADOR LÉXICO — LENGUAJE RAFI\n");
        sb.append("  Archivo: progfte.tok\n");
        sb.append(separador);
        sb.append("\n");

        // ── Lista de tokens en formato tabular ───────────────────────────────────
        sb.append(String.format(" %-5s | %-22s | %-20s | %-10s | %s%n",
                "NUM", "TOKEN", "LEXEMA", "REFERENCIA", "LINEA"));
        sb.append(divisor);

        int contador = 1;
        for (Token t : tokens) {
            sb.append(String.format(" %-5d | %-22s | %-20s | %-10d | %d%n",
                    contador++, t.tipo, t.lexema, t.ref, t.linea));
        }
        sb.append("\n");

        // ── Errores léxicos ───────────────────────────────────────────────────────
        sb.append(separador);
        sb.append("  ERRORES LÉXICOS\n");
        sb.append(separador);
        if (errores.isEmpty()) {
            sb.append("  Sin errores léxicos.\n");
        } else {
            for (String error : errores) {
                sb.append("  " + error + "\n");
            }
        }
        sb.append(separador);

        return sb.toString();
    }

    // CONSTRUIR TABLA DE SÍMBOLOS
    /*
     * Busca el patrón de declaración de variables del lenguaje RAFI:
     * decl → tipo nombreVar1, nombreVar2 ; → tipo nombreVar3 ; → inicio
     * Cada variable se almacena en un Map con:
     * Clave → nombre de la variable (lexema del identificador)
     * Valor → arreglo String[] con tres posiciones:
     * [0] tipo de dato ("entero", "cadena", "booleano")
     * [1] valor inicial ("0", '""', "false")
     * [2] número de línea donde fue declarada
     */
    private static Map<String, String[]> construirTablaSimbolos(List<Token> tokens) {
        Map<String, String[]> tabla = new LinkedHashMap<>();
        boolean dentroDecl = false;
        String tipoActual = "";
        int i = 0;

        while (i < tokens.size()) {
            Token t = tokens.get(i);
            // Al encontrar DECL se activa la bandera para empezar a registrar variables
            if (t.tipo.equals("DECL")) {
                dentroDecl = true;
                i++;
                continue;
            }

            // Al encontrar INICIO se desactiva la bandera — ya no hay más declaraciones
            if (t.tipo.equals("INICIO")) {
                dentroDecl = false;
                i++;
                continue;
            }

            // Dentro de decl: al encontrar un TIPO se leen todos los IDs hasta el ";"
            if (dentroDecl && t.tipo.equals("TIPO")) {
                tipoActual = t.lexema; // guarda entero, cadena, booleano
                i++;

                // Avanzar hasta el punto y coma registrando cada identificador encontrado
                while (i < tokens.size() && !tokens.get(i).tipo.equals("PC")) {
                    Token actual = tokens.get(i);
                    if (actual.nombre.equals("IDENTIFICADOR")) {
                        String nombre = actual.lexema;
                        if (tabla.containsKey(nombre)) {
                            System.out.println("ADVERTENCIA: Variable '" + nombre +
                                    "' declarada mas de una vez (línea " + actual.linea + ")");
                        } else {
                            tabla.put(nombre, new String[] {
                                    tipoActual,
                                    valorPorDefecto(tipoActual),
                                    String.valueOf(actual.linea)
                            });
                        }
                    }
                    i++;
                }
                i++; // saltar el punto y coma
                continue;
            }

            i++;
        }

        return tabla;
    }

    // GENERAR CONTENIDO DEL ARCHIVO .tab
    /*
     * Genera el contenido del archivo progfte.tab.
     *
     * Produce una tabla formateada con todas las variables declaradas
     * en la sección decl del programa fuente. Incluye la columna REF
     * con el número de referencia de los identificadores (siempre 300).
     *
     */
    private static String generarContenidoTabla(Map<String, String[]> tabla) {
        StringBuilder sb = new StringBuilder();

        // Encabezado con columna REF incluida
        sb.append(String.format("%-5s | %-20s | %-12s | %-10s | %-6s | %s%n",
                "No.", "VARIABLE", "TIPO", "VALOR INIT", "REF", "LINEA"));
        sb.append("-".repeat(70) + "\n");

        int contador = 1;
        for (Map.Entry<String, String[]> entrada : tabla.entrySet()) {
            sb.append(String.format("%-5d | %-20s | %-12s | %-10s | %-6d | %s%n",
                    contador++,
                    entrada.getKey(), // nombre de la variable
                    entrada.getValue()[0], // tipo: entero, cadena, booleano
                    entrada.getValue()[1], // valor inicial 0,"", false
                    300, // Ref siempre sera 300 para los identificadores
                    entrada.getValue()[2]));// linea de declaracion
        }
        return sb.toString();
    }

    // VALOR POR DEFECTO según tipo
    /*
     * Devuelve el valor inicial por defecto para un tipo de dato dado.
     * Esto se usa al construir la tabla de símbolos para asignar un valor
     * inicial a cada variable declarada, aunque el lenguaje RAFI no lo requiera
     * explícitamente.
     *
     * Para tipos no reconocidos, devuelve "indefinido" como indicador de error.
     */
    private static String valorPorDefecto(String tipo) {
        switch (tipo) {
            case "entero":
                return "0";
            case "cadena":
                return "\"\"";
            case "booleano":
                return "false";
            default:
                return "indefinido";
        }
    }

    // MÉTODO DEPURADOR
    /*
     * Recorre el código fuente carácter a carácter y construye una versión
     * limpia en UNA SOLA LÍNEA, eliminando todo lo que no forma parte
     * de la lógica del programa.
     * Reglas de depuración aplicadas:
     * Comentarios /* ... *\/ → se eliminan completamente sin dejar rastro
     * Saltos de línea \n → se reemplazan por un espacio simple
     * Tabuladores \t → se reemplazan por un espacio simple
     * Retornos de carro \r → se eliminan
     * Espacios múltiples → se reducen a un solo espacio
     */
    private static String depurar(String entrada) {
        StringBuilder resultado = new StringBuilder();
        int i = 0;

        while (i < entrada.length()) {
            char c = entrada.charAt(i);

            // Detectar inicio de comentario /* → saltar todo hasta */
            if (c == '/' && i + 1 < entrada.length() && entrada.charAt(i + 1) == '*') {
                i += 2; // saltar /*
                while (i + 1 < entrada.length()) {
                    if (entrada.charAt(i) == '*' && entrada.charAt(i + 1) == '/') {
                        i += 2; // saltar */
                        break;
                    }
                    i++;
                }
                continue;
            }

            // Saltos de línea, tabuladores y retornos de carro →
            // se reemplazan por un espacio simple para mantener separación entre palabras
            if (c == '\n' || c == '\t' || c == '\r') {
                // Solo agregar espacio si el último carácter no era ya un espacio
                if (resultado.length() > 0 &&
                        resultado.charAt(resultado.length() - 1) != ' ') {
                    resultado.append(' ');
                }
                i++;
                continue;
            }

            // Espacios múltiples consecutivos → reducir a uno solo
            if (c == ' ') {
                if (resultado.length() > 0 &&
                        resultado.charAt(resultado.length() - 1) != ' ') {
                    resultado.append(' ');
                }
                i++;
                continue;
            }

            // Cualquier otro carácter se copia tal cual
            resultado.append(c);
            i++;
        }

        // trim() elimina cualquier espacio residual al inicio y al final
        return resultado.toString().trim();
    }
}
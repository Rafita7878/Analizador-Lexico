# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Proyecto
Compilador en Java del lenguaje **RAFI** (Lenguajes y Autómatas 2). Código, comentarios y salidas están en español; mantener ese idioma.

## Compilar y ejecutar
No hay Maven/Gradle; todas las clases están en el paquete por defecto en la raíz (por eso las clases nuevas también van en la raíz: un paquete con nombre no puede importar `Cuadruplo`). Requiere JDK 11+ (proyecto IntelliJ configurado con JDK 21).

```bash
javac *.java
java Main
```

`Main` siempre lee `progfte.txt` del directorio actual (ruta fija). Para probar otro programa, edita `progfte.txt`. Si el programa usa `leerdig`/`leercad`, la ejecución pide datos por teclado (stdin).
Los `.class`, las salidas `progfte.{dep,tab,tok,ast,sem,ci,opt,asm,cob}`, la copia `MACROS.LIB` de la raíz y la carpeta `salida/` (trabajo de DOSBox) están en `.gitignore`. Argumentos de `Main`: `-<pasada>` desactiva una pasada de optimización, `-todas` las desactiva todas, `-fusion` desactiva la fusión relacional + `ifFalse` del código objeto, `-sinDos` no abre DOSBox (la fase 9 queda "no ejecutada") y `-emu8086` genera el `.asm` para emu8086 (también omite la fase 9). Si existe `progfte.in` (un valor por línea), se usa como entrada para verificar la optimización.

## Pruebas
    pruebas/ejecutar.sh              # todas las pruebas
    pruebas/ejecutar.sh ciclo -v     # una prueba, con salidas lado a lado y bitácora
    pruebas/ejecutar.sh -dos         # además ensambla los .asm con JWasm en DOSBox sin ventana (~70 s)

Cada subcarpeta de `pruebas/` tiene `progfte.txt` y `progfte.in`. `pruebas/Pruebas.java` compara `Ejecutor` vs `InterpreteCuadruplos` (código original), original vs optimizado, revisa el `.asm` con `VerificadorAsm` y compara `pruebas/Simulador8086` (ejecuta el `.asm`) vs `InterpreteCuadruplos` (optimizado); termina con código 1 si hay diferencias. Compila en `out/pruebas` (ignorado por git) y escribe cada `.asm`/`.cob` en `out/pruebas/asm/<prueba>/`. También acepta `-fusion`. Con `-dos` copia los `.asm` a `out/pruebas/dos/P01.ASM`… (nombres 8.3), los ensambla todos en **una** sesión de DOSBox sin ventana (solo ensambla, no ejecuta los `.EXE`) y cuenta como falla el que no ensamble. Sin `-dos` las pruebas nunca abren DOSBox.

`pruebas/demo` combina todas las pasadas (leerdig dentro de un mientras); las demás carpetas ejercitan una pasada cada una (`plegado`, `cse_*`, `mirilla_*`, `muerto_*`, `licm_*`, …), incluidos casos donde la pasada NO debe actuar. `objeto_cadenas` ejercita cadenas, booleanos y negativos en el código objeto; `objeto_marco`, líneas más largas que el marco, más de 21 líneas (desplazamiento) y una lectura de 80 caracteres. `promedios`, `promedios_limite` y `promedios_reprobado` son un programa completo (validación de entrada en ciclos, `/` con divisor leído) con entradas distintas; `profe` usa `y` como variable. `y` y `o` son operadores lógicos solo cuando siguen a un operando (variable, número, `)`, `verdadero`, `falso`); en cualquier otra posición el léxico los toma como nombres de variable (`entero x, y;`, `x := y + 1;`).

## Pipeline (orquestado en `Main.main`)
Cada fase corre solo si las anteriores no tuvieron errores (`ReporteFases.puedeEjecutar`); al final `Main` imprime el reporte por fase: éxito, errores con renglón/token, o "no ejecutada por errores previos".
1. `depurar()` → `progfte.dep` (sin comentarios `/* */` ni espacios extra)
2. `AnalizadorLexico.analizar()` → `List<Token>`; `Main.construirTablaSimbolos()` → `progfte.tab`; tokens + errores léxicos → `progfte.tok`. Los errores léxicos detienen las fases siguientes.
3. `AnalizadorSintactico` (descendente recursivo) → AST de `NodoArbol` → `progfte.ast`
4. `AnalizadorSemantico` recorre el AST y construye **su propia** tabla de símbolos → `progfte.sem`
5. `GeneradorCodigoIntermedio` → `progfte.ci`
6. `Optimizador` (Unidad 3) optimiza una copia de los cuádruplos → `progfte.opt` (en consola solo `resumenConsola()`). Si `verificacionCorrecta()` es falso, la fase cuenta como fallida.
7. `GeneradorCodigoObjeto` (Unidad 4) traduce los cuádruplos optimizados → `progfte.asm` + copia de `MACROS.LIB`, y `progfte.cob` (en consola solo `resumenConsola()`). Si no se genera, borra el `.asm`/`.cob` anteriores.
8. `Ejecutor` interpreta el AST con valores reales (corre si léxico/sintáctico/semántico pasaron); errores de tiempo de ejecución (p. ej. división entre 0) se lanzan como `ErrorEjecucion` y se reportan sin invalidar la compilación
9. Ensamblado y enlazado (`Main.ensamblarEnDos` + `EnsambladorDos`): JWasm en DOSBox, con ventana → `salida/dos/PROGFTE.EXE`, que se ejecuta ahí mismo. Ver la sección "Ensamblado y enlazado".

`AnalizadorSemantico`, `GeneradorCodigoIntermedio` y `Ejecutor` recorren el mismo AST usando los mismos nombres de nodo como strings (`SENTENCIAS`, `ASIGNACION`, `CONDICIONAL`, `CICLO`, `IMPRESION`, `LECTURA`, `EXPR_LOGICA`, `EXPR_RELACIONAL`, `EXPRESION`, `TERMINO`, `OPERADOR`, `ID`, `CENT`, `CLIT`, `MENOS`, `NO`, `SENTENCIAS_ENTONCES/SINO/CICLO`, …). Si cambias la forma del árbol en `AnalizadorSintactico`, actualiza los tres recorridos.

## Código intermedio
- **`Cuadruplo`** (`Cuadruplo.java`): campos públicos `String op, arg1, arg2, resultado`; los no usados son `""`. `aTresDirecciones()` lo convierte a texto de tres direcciones.
- **Generación**: `GeneradorCodigoIntermedio.generar(NodoArbol raiz)` llena `List<Cuadruplo> cuadruplos` mediante `emitir(...)`. `generarExpresion()` devuelve la "dirección" (nombre, constante o temporal) y crea un temporal `tN` por operador; los nodos envoltorio con un solo hijo no generan temporal. El `=` relacional de RAFI se emite como `==` para no confundirlo con la copia.
- **Etiquetas y saltos** (contadores `tN`/`LN` empiezan en 1, vía `nuevoTemporal()`/`nuevaEtiqueta()`):
  - Etiqueta: `("etiq", "", "", "L1")` → `L1:`
  - Salto incondicional: `("goto", "", "", "L2")`
  - Salto condicional: solo existe `ifFalse`: `("ifFalse", t3, "", "L1")` → `ifFalse t3 goto L1` (no hay `if ... goto`)
  - `si`: `ifFalse cond goto Lsino … [goto Lfin; Lsino: …] Lfin:`
  - `mientras`: `Linicio: cond; ifFalse cond goto Lfin … goto Linicio; Lfin:`
  - E/S: `("param", x, "", "")` + `("call", "impdig"|"impcad"|"leerdig"|"leercad", "1", "")`
- **No hay triplos implementados** todavía, solo cuádruplos y código de tres direcciones.

## Salida
No hay GUI: todo es consola + archivos. `GeneradorCodigoIntermedio.aTexto()` arma el texto (sección de tres direcciones, tabla de cuádruplos numerada desde 0, totales de cuádruplos/temporales/etiquetas); `Main` lo imprime en consola y lo escribe en `progfte.ci`.

## Optimización (Unidad 3)
- **`Optimizador`** recibe `List<Cuadruplo>` + tabla de símbolos del semántico y nunca modifica la lista original. Aplica las pasadas activas en orden, por vueltas, hasta punto fijo (máx. 10), porque unas habilitan a otras. Después `verificar()` ejecuta original y optimizado en `InterpreteCuadruplos` con las mismas entradas y compara lo impreso.
- **Pasadas** (interfaz `Pasada`, una clase `Pasada*` cada una; orden de registro en el constructor de `Optimizador`): `plegado`, `constantes`, `copias`, `algebraica`, `cse`, `mirilla`, `invariante`, `muerto`. Cada cambio se registra con `ctx.registrar(bloque, antes, despues, motivo)`; la bitácora sale agrupada por pasada.
- **Alcance**: `constantes`, `copias` y `cse` son locales (por `BloqueBasico`); `muerto` e `invariante` usan `AnalisisVida` (vivas IN/OUT globales); `invariante` detecta ciclos naturales por aristas de regreso.
- **Invariantes de corrección** que toda pasada debe respetar:
  - `param x` seguido de `call leerdig/leercad` **define** `x` (usar `AnalisisCuadruplo.usos/definida`, no leer los campos a mano).
  - Nunca plegar, eliminar ni sacar de un ciclo una `/` cuyo divisor no sea constante ≠ 0: el original debe fallar igual.
  - Nada es observable salvo lo impreso (ningún archivo muestra valores finales), así que las variables del usuario muertas también se eliminan.
  - Los temporales `tN` se asignan una sola vez; `copias` fusiona `t = expr; x = t` en `x = expr`, por eso los invariantes suelen tener como destino una variable del usuario.
  - Para calcular con constantes usar `InterpreteCuadruplos.operar()` (misma semántica que `Ejecutor`: `int` de Java, `y`/`o` sin cortocircuito).
- **Métricas** (`MetricasCodigo`): cuádruplos, temporales, etiquetas y cuádruplos ejecutados por el intérprete (sin contar `etiq`; una copia cuenta igual que una operación).

## Código objeto (Unidad 4)
- **`GeneradorCodigoObjeto`**: `generar(cuadruplosOptimizados, tablaSemantico)` → texto del `.asm` (8086 de 16 bits, sintaxis MASM, para JWasm). `escribirAsm(ruta)` escribe en CP437 y copia `recursos/MACROS.LIB` junto al `.asm` (`REPLACE_EXISTING`). **No modificar el contenido de `recursos/MACROS.LIB` sin preguntar** (macros `pushr popr gotoxy muestra cls getche lineaH lineaV marco centrar`); su nombre es 8.3 porque DOS no acepta otros.
- **Estructura del `.asm`**: `include MACROS.LIB` (sin comillas: JWasm las tomaría como parte del nombre), `DATOS SEGMENT`, `PILA SEGMENT STACK`, `CODIGO SEGMENT` con `INICIO:` (carga DS/ES), presentación (cls, marco, centrar, getche, cls), marco de ejecución (`marco 1, 1, 78, 23` + título `centrar 1, MSG_TITULO`), el programa (cada cuádruplo como comentario `; (i) ...` seguido de sus instrucciones), `DESPEDIDA:` ("Presiona una tecla para salir..." con `centrar 22` en la última fila interna del marco + getche + `gotoxy 0, 24`), `FIN_PROG:` (`MOV AH,4Ch / INT 21h`), rutinas de apoyo y `END INICIO`. Con `setEmu8086(true)` (`-emu8086`) empieza con `#make_exe#` y el include va con comillas (`include 'MACROS.LIB'`), la sintaxis de emu8086; JWasm no acepta ese archivo. `VerificadorAsm` exige el include correcto según haya o no `#make_exe#`.
- **Nombres**: variables `v_<nombre>` (saneado a ASCII: `año` → `v_a_F1o`; únicos sin distinguir mayúsculas porque MASM no las distingue), temporales `tN`, literales `c_N`, mensajes de lectura `m_<var>`, etiquetas del intermedio `LN` tal cual, internas `SIG_n`/`REL_n`/`DIV_n`.
- **Tipos**: entero y booleano → `DW 0` (falso = 0, verdadero = 1); cadena → `DB 81 DUP('$')` (máximo `LARGO_CADENA` = 80). Los temporales nunca son cadena. Texto con `cadenaDB()`: CP437, y la comilla simple, el `$` y los acentos como bytes numéricos. Una constante fuera de 16 bits se trunca con `(short)` y genera advertencia.
- **Traducción**: AX/BX = R1/R2 del Aho (DX en `IMUL`/`IDIV`, SI/DI para cadenas). `/` → `CWD + IDIV`, con `CMP BX,0 / JNE / JMP ERROR_DIV0` salvo divisor constante ≠ 0. Relacional → `CMP` + `MOV AX,1` + Jcc corto + `MOV AX,0`. Cadenas: `COPIAR_CAD`, `COMPARAR_CAD` (AX = -1/0/1 como `compareTo`). `ifFalse x goto L` → `CMP x,0 / JNE SIG / JMP L / SIG:`: el salto condicional solo brinca un `JMP`, así que nunca falla por distancia. `param` deja el argumento (AX para impdig, DX para cadenas y mensajes, DI para el búfer de leercad) y `call` hace `CALL IMP_DIG|IMP_CAD|LEER_DIG|LEER_CAD`.
- **getReg (Aho 8.6)**: descriptores de AX/BX (`descriptores`) evitan recargar un valor que ya está en registro; se vacían en cada etiqueta `etiq` y en `goto`. Las rutinas conservan todos los registros salvo AX cuando lo devuelven (`LEER_DIG`, `COMPARAR_CAD`); si se cambia una rutina, mantener esa regla o vaciar los descriptores tras el CALL.
- **Fusión** (`setFusion`, `-fusion`): `t = a rel b; ifFalse t goto L` → `CMP` + salto, sin guardar `t`, si `t` es temporal y solo aparece en esos dos cuádruplos. El `.cob` dice si estuvo activa y da el costo con y sin ella.
- **Costos** (`costo(instruccion)`, Aho pág. 515): 1 + 1 por cada operando que no sea registro (memoria, inmediato o etiqueta destino de salto/CALL); etiquetas y notas valen 0; el prefijo `REP` no cuenta. Cada `Traduccion` (un cuádruplo) guarda sus `Instruccion` con texto, desarrollo, costo y descripción.
- **Rutinas de apoyo** (`textoRutina`, solo las usadas, sin macros para poder costearlas): `IMP_DIG`, `IMP_CAD`, `LEER_DIG` (espacios y signo; si la entrada no es válida repite con el mismo mensaje que el `Ejecutor`), `LEER_CAD`, `COPIAR_CAD`, `COMPARAR_CAD`, `ERROR_DIV0` (mensaje y `JMP DESPEDIDA`), y las de pantalla que esas necesitan (`DEPENDENCIAS`): `PONER_CAR`, `PONER_CAD`, `NUEVA_LINEA`, `LEER_LINEA`. Sus saltos condicionales deben quedar cerca (o usar salto inverso + JMP).
- **Marco de ejecución**: el marco de la pantalla de ejecución se queda hasta salir. Constantes `MARCO_*`, `FILA_SUP`..`FILA_INF` (2..22) y `COL_IZQ`..`COL_DER` (3..76, interior de 74 columnas). No se usa la última fila/columna de la pantalla (la macro `marco` escribe con `INT 10h/0Eh` y en la esquina inferior derecha desplazaría todo). **Toda salida pasa por `PONER_CAR`** (AL; `INT 10h/02h` a `FILA_ACT`/`COL_ACT` + `INT 21h/02h`; si la fila ya está llena, primero `NUEVA_LINEA`) y cada línea termina con `CALL NUEVA_LINEA` (baja una fila; en la 22 desplaza solo el interior con `INT 10h/06h`). Nada de `INT 21h/09h` ni `13,10`: DOS escribiría sobre el borde. `LEER_LINEA` sustituye a `INT 21h/0Ah`: lee con `INT 21h/08h`, hace el eco con `PONER_CAR`, acepta hasta `LARGO_CADENA` caracteres en `BUF_LECTURA` (`[máx][leídos][car…]`), ignora teclas de control y extendidas, y el retroceso nunca borra el mensaje y sube a la fila anterior si la línea se había partido.
- **Reporte `progfte.cob`** (`aTextoReporte()`): segmento de datos, cada cuádruplo con la tabla INSTRUCCIÓN | DESARROLLO | COSTO | DESCRIPCIÓN y su costo, resumen por cuádruplo, costo total, costo con/sin fusión, costo estático de las rutinas, advertencias y diferencias con Java.
- **`pruebas/Simulador8086`**: modela una pantalla de 80×25 con cursor (`INT 10h/02h` y `06h`, `INT 21h/02h` y `08h`). Es un error escribir fuera del interior del marco o desplazar otra ventana. Las líneas lógicas que compara con el intérprete se cierran en cada `CALL NUEVA_LINEA` salvo la que hace `PONER_CAR` (corte visual); la entrada llega tecla por tecla (valor + Enter). Si se renombran estas rutinas, actualizar el simulador.
- **`VerificadorAsm`**: revisión estática (encabezado, segmentos/PROC balanceados, símbolos definidos una vez, destinos de saltos/CALL, operandos y argumentos de macro declarados, mnemónicos conocidos, saltos condicionales a ≤ 20 instrucciones). Si se emite un mnemónico nuevo, agregarlo a `MNEMONICOS` y a `pruebas/Simulador8086`.
- **Diferencias con el `Ejecutor`**: el 8086 usa enteros de 16 bits (−32768..32767) y Java `int` de 32; los resultados fuera de rango dan la vuelta, y `-32768 / -1` provoca INT 0. Las cadenas se comparan por bytes CP437 (igual que Java en ASCII) y un `$` dentro de un literal corta su impresión.

## Ensamblado y enlazado (fase 9: DOSBox + JWasm)
- **Herramienta**: `herramientas/dos/JWASMR.EXE` (JWasm 2.18 del paquete FreeDOS, licencia Sybase Open Watcom en `JWASM-LICENSE.TXT`, ver su `README.md`). Está en el repo a propósito. No hay MASM y el `LINK` de Microsoft no corre en DOSBox (pide `DOSXNT.EXE`).
- **`jwasmr -mz` ensambla Y enlaza en un solo paso** (ejecutable DOS MZ, sin `.OBJ`). Por eso todo debe resolverse dentro del módulo: nada de `EXTRN`; macros por `include`, rutinas en el propio `.asm`.
- **`EnsambladorDos`** (también lo usan las pruebas): `herramientaFaltante()` (JWASMR.EXE y `dosbox` en el PATH), `prepararCarpeta()`, `escribirBat()` (CR/LF, CP437), `comandoJwasm()`, `lanzarDosBox(carpeta, bat, sinVentana, límite)`, `leerResultado()`.
- **`Main`**: en `salida/dos/` copia PROGFTE.ASM, MACROS.LIB y JWASMR.EXE, escribe `COMPILA.BAT` (`jwasmr -mz progfte.asm > ENSAM.TXT` y, si existe `PROGFTE.EXE`, lo ejecuta), avisa en consola, abre DOSBox **con ventana** (configuración del usuario) y espera a que se cierre. Si el programa usa `leerdig`/`leercad`, los datos se vuelven a pedir dentro de DOSBox. El reporte muestra la ruta del `.EXE` o los errores de JWasm tal cual (`PROGFTE.ASM(n) : Error ...`). Si falta DOSBox o JWASMR.EXE, o se usa `-sinDos`/`-emu8086`, la fase queda "no ejecutada" con el motivo (`ReporteFases.noEjecutada(fase, motivo)`), sin invalidar la compilación.
- **Detalles de DOSBox**:
  - Un `.BAT` lanzado con `-c` sin `CALL` no regresa, y el `-c "exit"` nunca se ejecutaría; por eso se usa `-c "CALL COMPILA.BAT"`.
  - DOS solo admite nombres 8.3.
  - El modo sin ventana (solo pruebas) usa `SDL_VIDEODRIVER=offscreen` (`dummy` aborta por falta de OpenGL), `--noprimaryconf --nolocalconf --set output=surface --set mixer:nosound=true` y un límite de tiempo.
  - La bitácora de DOSBox queda en `dosbox.log`.
- **El resumen de JWasm ("0 errors") no es confiable**: lo imprime incluso cuando no pudo abrir el include. El resultado se decide por las líneas `Error/Fatal A####` y porque exista el `.EXE`.

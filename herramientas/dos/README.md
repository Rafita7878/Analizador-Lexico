# herramientas/dos — ensamblador para DOSBox

Esta carpeta contiene el ensamblador con el que la fase 9 del compilador RAFI
("Ensamblado y enlazado") convierte `progfte.asm` en `PROGFTE.EXE` dentro de DOSBox.

| Archivo             | Qué es |
|---------------------|--------|
| `JWASMR.EXE`        | JWasm 2.18, versión de modo real para DOS (16 bits) |
| `JWASM-LICENSE.TXT` | Licencia de JWasm (Sybase Open Watcom Public License 1.0) |

## Qué es JWasm

JWasm es un ensamblador gratuito y de código abierto compatible con MASM (el
Macro Assembler de Microsoft). Lo usamos porque no tenemos MASM y porque el `LINK`
de Microsoft no corre en DOSBox (pide `DOSXNT.EXE`).

Con la opción `-mz`, JWasm **ensambla y enlaza en un solo paso** y escribe un
ejecutable DOS en formato MZ, sin un `.OBJ` intermedio ni un enlazador aparte:

    jwasmr -mz progfte.asm      → PROGFTE.EXE

Por eso todo tiene que resolverse dentro del mismo módulo (sin `EXTRN`): las
macros llegan por `include MACROS.LIB` y las rutinas de apoyo se generan en el
propio `.asm`.

## De dónde viene

`JWASMR.EXE` se tomó del paquete **JWasm 2.18** de FreeDOS (paquete `jwasm` del
repositorio de software de FreeDOS), sin modificarlo.

SHA-256 de `JWASMR.EXE`:

    f1f64ebbfd3ec78ddd32033bbf5495c10ee71fcf8b27e18c8256de12eac9e301

## Licencia

JWasm se distribuye bajo la **Sybase Open Watcom Public License 1.0** (texto
completo en `JWASM-LICENSE.TXT`). Esa licencia permite redistribuir el programa
siempre que se acompañe de la licencia, por eso ambos archivos están en el repositorio.
El resto del compilador RAFI no queda sujeto a esta licencia: solo se invoca
`JWASMR.EXE` como programa externo.

## Uso desde el compilador

`java Main` copia `JWASMR.EXE`, `PROGFTE.ASM` y `MACROS.LIB` a `salida/dos/`, escribe
`COMPILA.BAT` y abre DOSBox. No hace falta copiar nada a mano. Ver `CLAUDE.md`.

#!/usr/bin/env bash
# Compila el compilador RAFI + el arnés de pruebas (y el simulador 8086) en out/pruebas y ejecuta
# todas las pruebas de pruebas/*/progfte.txt.
#
#   pruebas/ejecutar.sh              todas las pruebas, resumen
#   pruebas/ejecutar.sh -v           con salidas lado a lado, bitácora y código
#   pruebas/ejecutar.sh ciclo -v     solo la prueba "ciclo"
#   pruebas/ejecutar.sh -copias      con la pasada "copias" desactivada
#   pruebas/ejecutar.sh -dos         además ensambla cada .asm con JWasm en DOSBox, sin ventana
#                                    (una sola sesión; no ejecuta los .EXE)
set -e
cd "$(dirname "$0")/.."
mkdir -p out/pruebas
javac -encoding UTF-8 -d out/pruebas *.java pruebas/Pruebas.java pruebas/Simulador8086.java
java -cp out/pruebas Pruebas "$@"

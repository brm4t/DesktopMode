# SPDX-License-Identifier: GPL-3.0-or-later
# Parte nativa del plugin "Gioco dal PC": moonlight-common-c (protocollo di Sunshine/GameStream),
# enet, mbedTLS (cifratura dello stream al posto di OpenSSL) e il ponte JNI verso Kotlin.
# Le librerie sono submodule git: `git submodule update --init --recursive`.
cmake_minimum_required(VERSION 3.22.1)
project(fdc_moonlight C)

set(CMAKE_C_STANDARD 11)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# --- mbedTLS: solo i sorgenti della libreria (niente programmi, test né "framework", che
# servono solo al loro CMake e a Python). I file generati sono già nel tag di rilascio.
set(MBEDTLS_DIR ${CMAKE_CURRENT_SOURCE_DIR}/mbedtls)
file(GLOB MBEDTLS_SRC ${MBEDTLS_DIR}/library/*.c)
add_library(mbedcrypto STATIC ${MBEDTLS_SRC})
target_include_directories(mbedcrypto PUBLIC ${MBEDTLS_DIR}/include PRIVATE ${MBEDTLS_DIR}/library)

# --- enet (canale di controllo)
set(ENET_NO_INSTALL ON CACHE BOOL "" FORCE)
set(MLC_DIR ${CMAKE_CURRENT_SOURCE_DIR}/moonlight-common-c)
add_subdirectory(${MLC_DIR}/enet enet)

# --- moonlight-common-c. Senza Pairing.c: con mbedTLS l'associazione in C non è disponibile (e
# vorrebbe expat); la fa il plugin in Kotlin (NvHttp), con la crittografia di Android.
file(GLOB MLC_SRC ${MLC_DIR}/src/*.c)
list(FILTER MLC_SRC EXCLUDE REGEX ".*/Pairing\\.c$")
list(APPEND MLC_SRC
    ${MLC_DIR}/nanors/rs.c
    ${MLC_DIR}/nanors/deps/obl/oblas_common.c
    ${MLC_DIR}/nanors/deps/obl/oblas_lite.c
)
add_library(moonlight-common-c STATIC ${MLC_SRC})
target_compile_definitions(moonlight-common-c PRIVATE USE_MBEDTLS HAS_SOCKLEN_T NDEBUG)
target_compile_options(moonlight-common-c PRIVATE -Wno-unused-parameter)
target_include_directories(moonlight-common-c PUBLIC ${MLC_DIR}/src)
target_include_directories(moonlight-common-c PRIVATE
    ${MLC_DIR}/nanors
    ${MLC_DIR}/nanors/deps
    ${MLC_DIR}/nanors/deps/obl
)
target_link_libraries(moonlight-common-c PRIVATE enet mbedcrypto)

# --- Ponte JNI (MoonBridge.kt)
add_library(moonlight-jni SHARED moonlight-jni.c)
target_link_libraries(moonlight-jni moonlight-common-c enet mbedcrypto log)

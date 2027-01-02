cmake_minimum_required(VERSION 3.22.1)
project(rho_tts LANGUAGES C CXX)

# Kanti Tiny (English, 24 kHz mono PCM, pure C99, zero malloc)
add_library(kanti_engine STATIC
    kanti/kt.c
    kanti/g2p.c
)
set_target_properties(kanti_engine PROPERTIES
    C_STANDARD 99
    C_STANDARD_REQUIRED ON
    POSITION_INDEPENDENT_CODE ON
)
target_include_directories(kanti_engine PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/kanti)
target_compile_definitions(kanti_engine PRIVATE KT_WEIGHTS="kt_weights.h")
target_compile_options(kanti_engine PRIVATE
    -O3
    -ffp-contract=off
)

# Unified JNI library combining Lvdou (Chinese), Zhima G2P (Hanzi -> Pinyin), and Kanti Tiny (English)
add_library(rho_tts SHARED
    rho_tts_jni.cpp
)
set_target_properties(rho_tts PROPERTIES
    CXX_STANDARD 20
    CXX_STANDARD_REQUIRED ON
)
target_include_directories(rho_tts PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_options(rho_tts PRIVATE
    -O2
    -fno-exceptions
    -fno-rtti
)
target_link_libraries(rho_tts
    kanti_engine
    m
    log
)

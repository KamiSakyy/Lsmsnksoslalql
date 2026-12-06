cmake_minimum_required(VERSION 3.22.1)
project(htmlvault C CXX)

# VAULT_GEN points at build/generated/vault, where tools/pack.py drops the
# per-build secrets: cpp/vault_pepper.h and cpp/shares/vault_s###.cpp
if(NOT DEFINED VAULT_GEN)
    message(FATAL_ERROR "VAULT_GEN is not set - run tools/pack.py (the Gradle task vaultPack does it)")
endif()

set(VAULT_FLAGS -Os -fno-exceptions -fno-rtti -fvisibility=hidden -ffunction-sections
                -fdata-sections -fno-stack-protector -Wall)

# ---------------------------------------------------------------- core ----
add_library(vaultcore SHARED
        jni_bridge.cpp
        unseal.cpp
        aes.cpp
        sha256.cpp)

target_include_directories(vaultcore PRIVATE ${VAULT_GEN}/cpp ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_options(vaultcore PRIVATE ${VAULT_FLAGS})
target_link_libraries(vaultcore dl log)
set_target_properties(vaultcore PROPERTIES LINK_FLAGS "-Wl,--gc-sections -Wl,--exclude-libs,ALL -s")

# -------------------------------------------------------- share libraries ----
# One tiny .so per key share. Each one stores share^mask and mask separately,
# so the bytes on disk are never the share itself - you have to run the code.
file(GLOB VAULT_SHARE_SRCS ${VAULT_GEN}/cpp/shares/*.cpp)
if(NOT VAULT_SHARE_SRCS)
    message(FATAL_ERROR "no share sources found in ${VAULT_GEN}/cpp/shares - run tools/pack.py")
endif()
list(SORT VAULT_SHARE_SRCS)

foreach(src ${VAULT_SHARE_SRCS})
    get_filename_component(name ${src} NAME_WE)
    add_library(${name} SHARED ${src})
    target_compile_options(${name} PRIVATE ${VAULT_FLAGS})
    set_target_properties(${name} PROPERTIES
            OUTPUT_NAME ${name}
            PREFIX "lib"
            LINK_FLAGS "-Wl,--gc-sections -s")
endforeach()

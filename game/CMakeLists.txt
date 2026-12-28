# What is written by hand around the recompiled game: hooks, menus, saves and the mod runtime. It is linked into one
# relocatable object; the app links it with the game code it generates from the player's disc.
cmake_minimum_required(VERSION 3.25)
project(donut LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 23)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

set(ENGINE "${CMAKE_CURRENT_SOURCE_DIR}/../engine")
add_subdirectory("${ENGINE}" engine)
find_package(Python3 COMPONENTS Interpreter REQUIRED)

# The mod runtime.
set(API "${CMAKE_CURRENT_BINARY_DIR}/api")
add_custom_command(OUTPUT "${API}/api_catalog.h"
    COMMAND Python3::Interpreter "${CMAKE_CURRENT_SOURCE_DIR}/tools/generate_api.py"
        --source "${CMAKE_CURRENT_SOURCE_DIR}/modkit/api.json" --output "${API}"
    DEPENDS modkit/api.json tools/generate_api.py VERBATIM)
file(GLOB LUA_SOURCES CONFIGURE_DEPENDS modkit/thirdparty/lua/*.c)
set_source_files_properties(${LUA_SOURCES} PROPERTIES LANGUAGE CXX)
add_library(modkit_lua OBJECT ${LUA_SOURCES})
target_include_directories(modkit_lua PUBLIC modkit/thirdparty/lua)
target_compile_definitions(modkit_lua PRIVATE SIMPSONS_BUILD_LUA LUA_USE_POSIX)
target_compile_options(modkit_lua PRIVATE -include "${CMAKE_CURRENT_SOURCE_DIR}/modkit/src/lua_cxx.h")
file(GLOB MODKIT_SOURCES CONFIGURE_DEPENDS modkit/src/*.cpp)
add_library(modkit OBJECT ${MODKIT_SOURCES} "${API}/api_catalog.h" "${ENGINE}/thirdparty/crypto/sha256.cpp")
target_include_directories(modkit PUBLIC modkit/include modkit/src "${ENGINE}/thirdparty/inja/third_party/include"
    PRIVATE "${API}" modkit/thirdparty/lua "${ENGINE}/thirdparty/crypto")

# Fonts for the screens drawn over the game.
set(EMBEDDED "${CMAKE_CURRENT_BINARY_DIR}/embedded")
foreach(font LuckiestGuy-Regular Roboto-Regular Roboto-Bold)
    string(REPLACE "-" "" symbol "${font}")
    file(READ "fonts/${font}.ttf" hex HEX)
    string(LENGTH "${hex}" length)
    math(EXPR size "${length} / 2")
    string(REGEX REPLACE "([0-9a-f][0-9a-f])" "0x\\1," bytes "${hex}")
    file(CONFIGURE OUTPUT "${EMBEDDED}/${symbol}.h" @ONLY CONTENT
        "#pragma once\ninline constexpr unsigned char k${symbol}[${size}] = {${bytes}};\n")
endforeach()

file(GLOB GAME_SOURCES CONFIGURE_DEPENDS src/*.cpp)
list(REMOVE_ITEM GAME_SOURCES "${CMAKE_CURRENT_SOURCE_DIR}/src/android_art.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/src/modkit_android.cpp")
add_library(game OBJECT ${GAME_SOURCES} "${ENGINE}/src/ui/windowed_app_main_android.cpp" "${ENGINE}/src/ui/rex_app.cpp")
target_include_directories(game PRIVATE src "${EMBEDDED}" $<TARGET_PROPERTY:imgui,INTERFACE_INCLUDE_DIRECTORIES>
    $<TARGET_PROPERTY:xxhash,INTERFACE_INCLUDE_DIRECTORIES> $<TARGET_PROPERTY:modkit,INTERFACE_INCLUDE_DIRECTORIES>)
target_compile_definitions(game PRIVATE REXGLUE_BUILD_CONFIG="$<CONFIG>")
target_link_libraries(game PRIVATE rex::runtime SDL3::SDL3 fmt::fmt snappy)

# The engine uses LTO; an object meant for another linker cannot.
foreach(target game modkit modkit_lua snappy)
    target_compile_options(${target} PRIVATE -fno-lto)
endforeach()
set(GAME_OBJECTS $<TARGET_OBJECTS:game> $<TARGET_OBJECTS:modkit> $<TARGET_OBJECTS:modkit_lua>)
add_custom_command(OUTPUT "${CMAKE_BINARY_DIR}/out/game.o"
    COMMAND "${CMAKE_LINKER}" -m aarch64linux -r -o "${CMAKE_BINARY_DIR}/out/game.o" ${GAME_OBJECTS}
        --whole-archive $<TARGET_FILE:snappy>
    DEPENDS ${GAME_OBJECTS} snappy COMMAND_EXPAND_LISTS VERBATIM)
add_custom_target(game_object ALL DEPENDS "${CMAKE_BINARY_DIR}/out/game.o")

# The launcher's pictures: frames of the game's VP6 videos. The engine's FFmpeg only has what the sound needs.
set(FFMPEG "${ENGINE}/thirdparty/FFmpeg")
set(ART "${CMAKE_CURRENT_BINARY_DIR}/art")
file(READ "${FFMPEG}/config_android_aarch64.h" config)
foreach(flag CONFIG_VP6_DECODER CONFIG_H264CHROMA CONFIG_HPELDSP CONFIG_HUFFMAN CONFIG_VIDEODSP CONFIG_VP3DSP CONFIG_VP56DSP)
    string(REGEX REPLACE "#define ${flag} 0\n" "#define ${flag} 1\n" config "${config}")
endforeach()
foreach(flag ARCH_AARCH64 HAVE_NEON HAVE_ARMV8 HAVE_VFP HAVE_INLINE_ASM)
    string(REGEX REPLACE "#define ${flag} 1\n" "#define ${flag} 0\n" config "${config}")
endforeach()
file(CONFIGURE OUTPUT "${ART}/config.h" CONTENT "${config}" @ONLY)
file(CONFIGURE OUTPUT "${ART}/libavutil/avconfig.h" CONTENT "#ifndef AVUTIL_AVCONFIG_H\n#define AVUTIL_AVCONFIG_H\n#define AV_HAVE_BIGENDIAN 0\n#define AV_HAVE_FAST_UNALIGNED 1\n#endif\n" @ONLY)
file(CONFIGURE OUTPUT "${ART}/libavutil/ffversion.h" CONTENT "#ifndef AVUTIL_FFVERSION_H\n#define AVUTIL_FFVERSION_H\n#define FFMPEG_VERSION \"4.4\"\n#endif\n" @ONLY)
set(VP6_SOURCES)
foreach(name vp6 vp6dsp vp56 vp56data vp56dsp vp56rac h264chroma hpeldsp huffman videodsp vp3dsp)
    list(APPEND VP6_SOURCES "${FFMPEG}/libavcodec/${name}.c")
endforeach()
add_library(vp6 STATIC ${VP6_SOURCES})
target_include_directories(vp6 BEFORE PRIVATE "${ART}")
target_include_directories(vp6 PRIVATE "${FFMPEG}" "${FFMPEG}/compat/atomics/gcc")
target_compile_definitions(vp6 PRIVATE HAVE_AV_CONFIG_H _USE_MATH_DEFINES)
target_compile_options(vp6 PRIVATE -w -O2)  # FFmpeg relies on dead code elimination
add_library(simpsons_art SHARED src/android_art.cpp src/modkit_android.cpp $<TARGET_OBJECTS:modkit> $<TARGET_OBJECTS:modkit_lua>)
set_target_properties(simpsons_art PROPERTIES LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/out")
target_include_directories(simpsons_art BEFORE PRIVATE "${ART}")
target_include_directories(simpsons_art PRIVATE "${FFMPEG}" $<TARGET_PROPERTY:modkit,INTERFACE_INCLUDE_DIRECTORIES>)
target_link_libraries(simpsons_art PRIVATE vp6 libavcodec libavutil)
target_link_options(simpsons_art PRIVATE -Wl,--exclude-libs,ALL)

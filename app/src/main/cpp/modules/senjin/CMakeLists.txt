# Senjin Aleste module (librd_senjin.so), built from the decomp project.
#   SENJIN_DIR      decomp\Senjin Aleste\github\senjin-aleste-native (the public repository: native/, kit/, VERSION)
#   SENJIN_GEN_DIR  recompiled C generated from the user's own exe (recomp/gen of the repository, ./build.sh or recomp/gen.sh)
#   SENJIN_FFMPEG_DIR      FFmpeg built for Android arm64 (static libavformat/libavcodec/libavutil, xWMA demuxer + WMA decoders:
#                   see the repository's android/build_deps.sh)
#   SENJIN_FREETYPE_DIR    FreeType built for Android arm64 (static, no optional dependencies, same script)
file(READ "${SENJIN_DIR}/VERSION" SENJIN_VERSION)
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${SENJIN_DIR}/VERSION")
string(STRIP "${SENJIN_VERSION}" SENJIN_VERSION)
file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/gen/version.h"
     "#define SALE_VERSION \"${SENJIN_VERSION}\"\n#define SALE_VERSION_FULL \"${SENJIN_VERSION}+android\"\n")
file(GLOB SENJIN_GEN_SRC "${SENJIN_GEN_DIR}/rc_*.c")
file(GLOB SENJIN_NATIVE_SRC "${SENJIN_DIR}/native/*.c")
add_library(rd_senjin SHARED ${SENJIN_GEN_SRC} ${SENJIN_NATIVE_SRC}
    "${SENJIN_DIR}/kit/recomp_x86/x86rt.c" "${SENJIN_DIR}/native/android/main_android.c")
target_include_directories(rd_senjin BEFORE PRIVATE "${SENJIN_DIR}/native/android" "${CMAKE_CURRENT_BINARY_DIR}/gen"
    "${SENJIN_DIR}/native" "${SENJIN_DIR}/kit/recomp_x86" "${SENJIN_GEN_DIR}" "${SENJIN_FFMPEG_DIR}/include" "${SENJIN_FREETYPE_DIR}/include/freetype2")
target_compile_definitions(rd_senjin PRIVATE SA_ANDROID SA_GLES SA_LIBAV)
target_compile_options(rd_senjin PRIVATE -O1 -w -fno-strict-aliasing)
target_link_libraries(rd_senjin "${SENJIN_FFMPEG_DIR}/lib/libavformat.a" "${SENJIN_FFMPEG_DIR}/lib/libavcodec.a" "${SENJIN_FFMPEG_DIR}/lib/libavutil.a"
    "${SENJIN_FREETYPE_DIR}/lib/libfreetype.a"
    EGL GLESv3 dl log m)
target_link_options(rd_senjin PRIVATE -Wl,-Bsymbolic)   # FFmpeg's arm64 assembly refers to its tables directly
message(STATUS "Senjin Aleste module ${SENJIN_VERSION}: ${SENJIN_DIR}")

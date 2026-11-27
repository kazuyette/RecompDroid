# Hyper Neo Geo 64 module (librd_hng64.so), built from the decomp project.
#   HNG64_DIR  decomp\HNG64 (runtime/, recomp/ with the generated C, src/port/main_android.c, VERSION)
#   KIT_DIR    decomp\_kit (crt/kit_crt_geom.c, built for OpenGL ES with -DKIT_GLES)
# One module for the seven games: each game's pack holds it with game/hng64.zip + game/<game>.zip (read in place).
file(READ "${HNG64_DIR}/VERSION" HNG64_VERSION)
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${HNG64_DIR}/VERSION")
string(STRIP "${HNG64_VERSION}" HNG64_VERSION)
set(R "${HNG64_DIR}/runtime")
file(GLOB HNG64_GEN "${HNG64_DIR}/recomp/*/*.c")
add_library(rd_hng64 SHARED
    ${R}/hng64_runtime.c ${R}/hng64_romset.c ${R}/hng64_games.c ${R}/hng64_code.c ${R}/hng64_video.c ${R}/hng64_3d.c
    ${R}/hng64_gl.c ${R}/hng64_sound.c ${R}/l7a1045.c ${R}/third_party/miniz/miniz.c
    ${KIT_DIR}/crt/kit_crt_geom.c
    ${HNG64_GEN}
    ${HNG64_DIR}/src/port/main_android.c)
target_include_directories(rd_hng64 PRIVATE "${R}" "${R}/third_party" "${KIT_DIR}/crt" "${CMAKE_CURRENT_SOURCE_DIR}/../../include")
target_compile_definitions(rd_hng64 PRIVATE HNG64_VERSION="${HNG64_VERSION}" HNG64_NO_MAIN HNG64_GLES KIT_GLES)
target_compile_options(rd_hng64 PRIVATE -O2 -w -fno-strict-aliasing -ffp-contract=off)
# generated code: -O1 as the PC build; files with a huge computed-jump switch at -O0 (tools/build_win.sh)
set_source_files_properties(${HNG64_GEN} PROPERTIES COMPILE_OPTIONS "-O1")
set_source_files_properties("${HNG64_DIR}/recomp/sams64/recomp_00.c" PROPERTIES COMPILE_OPTIONS "-O0")   # 2300-case switch
target_link_libraries(rd_hng64 EGL GLESv3 log m)
target_link_options(rd_hng64 PRIVATE -Wl,-z,max-page-size=16384)
message(STATUS "Hyper Neo Geo 64 module ${HNG64_VERSION}: ${HNG64_DIR}")

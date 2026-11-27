# Virtua Fighter 3 module (librd_vf3.so), built from the decomp project.
#   VF3_DIR         decomp\Virtua Fighter 3 (sources, VERSION)
#   VF3_RECOMP_DIR  output of "Virtua Fighter 3/tools/recomp" (holds out/*.cpp)
#   SIMDE_DIR       simde include dir (the folder that contains x86/avx.h)
#   KIT_DIR         decomp\_kit (CRT filter, model3\ = Model 3 code shared by the Model 3 ports), default: next to the VF3 folder
file(READ "${VF3_DIR}/VERSION" VF3_VERSION)
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${VF3_DIR}/VERSION")   # new version -> reconfigure
string(STRIP "${VF3_VERSION}" VF3_VERSION)
file(GLOB VF3_RECOMP_SRC "${VF3_RECOMP_DIR}/out/*.cpp")

set(S "${VF3_DIR}/src")
if(NOT KIT_DIR)
    get_filename_component(KIT_DIR "${VF3_DIR}/../_kit" ABSOLUTE)
endif()
add_library(rd_vf3 SHARED
    ${VF3_RECOMP_SRC}
    ${S}/runtime/vf3_runtime.cpp ${KIT_DIR}/model3/net/netboard.cpp
    ${S}/port/main_android.cpp ${S}/port/romset.c ${KIT_DIR}/model3/port/m3_zip.c ${KIT_DIR}/model3/runtime/m3_texram.c
    ${KIT_DIR}/model3/r3d/r3d.c ${KIT_DIR}/model3/r3d/r3d_soft.c ${KIT_DIR}/model3/r3d/r3d_gl.c ${KIT_DIR}/model3/r3d/r3d_hd.c ${KIT_DIR}/model3/tilegen/tilegen.c
    ${KIT_DIR}/crt/kit_crt_geom.c
    ${KIT_DIR}/model3/audio/scsp.c ${KIT_DIR}/model3/audio/snd_board.c ${S}/audio/snd68k_code.c)
target_include_directories(rd_vf3 PRIVATE "${VF3_RECOMP_DIR}/out" "${SIMDE_DIR}" "${S}/port" "${KIT_DIR}/crt" "${KIT_DIR}/model3")
target_compile_definitions(rd_vf3 PRIVATE VF3_VERSION="${VF3_VERSION}" R3D_GLES KIT_GLES)
target_compile_options(rd_vf3 PRIVATE -O2 -w $<$<COMPILE_LANGUAGE:CXX>:-std=c++20>)
set_source_files_properties(${S}/audio/snd68k_code.c PROPERTIES COMPILE_OPTIONS "-O1")   # as build_win.sh
target_link_libraries(rd_vf3 EGL GLESv3 dl log m)
message(STATUS "Virtua Fighter 3 module ${VF3_VERSION}: ${VF3_DIR}")

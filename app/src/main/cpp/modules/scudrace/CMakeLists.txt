# Scud Race module (librd_scudrace.so), built from the decomp project.
#   SCUD_DIR         decomp\Scud Race (sources, VERSION)
#   SCUD_RECOMP_DIR  output of "Scud Race/tools/recomp/regen.sh" (holds out/*.cpp)
#   SIMDE_DIR        simde include dir (the folder that contains x86/avx.h)
#   KIT_DIR          decomp\_kit (CRT filter, model3\ = Model 3 code shared by Scud Race and Daytona USA 2), default: next to the Scud Race folder
file(READ "${SCUD_DIR}/VERSION" SCUD_VERSION)
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${SCUD_DIR}/VERSION")   # new version -> reconfigure
string(STRIP "${SCUD_VERSION}" SCUD_VERSION)
file(GLOB SCUD_RECOMP_SRC "${SCUD_RECOMP_DIR}/out/*.cpp")

set(S "${SCUD_DIR}/src")
if(NOT KIT_DIR)
    get_filename_component(KIT_DIR "${SCUD_DIR}/../_kit" ABSOLUTE)
endif()
add_library(rd_scudrace SHARED
    ${SCUD_RECOMP_SRC}
    ${S}/runtime/scud_runtime.cpp ${KIT_DIR}/model3/net/netboard.cpp
    ${S}/port/main_android.cpp ${S}/port/romset.c ${KIT_DIR}/model3/port/m3_zip.c ${KIT_DIR}/model3/runtime/m3_texram.c
    ${KIT_DIR}/model3/r3d/r3d.c ${KIT_DIR}/model3/r3d/r3d_soft.c ${KIT_DIR}/model3/r3d/r3d_gl.c ${KIT_DIR}/model3/r3d/r3d_hd.c ${KIT_DIR}/model3/tilegen/tilegen.c
    ${KIT_DIR}/crt/kit_crt_geom.c
    ${KIT_DIR}/model3/audio/mp2.c ${S}/audio/dsb.c ${KIT_DIR}/model3/audio/scsp.c ${KIT_DIR}/model3/audio/snd_board.c ${S}/audio/snd68k_code.c)
target_include_directories(rd_scudrace PRIVATE "${SCUD_RECOMP_DIR}/out" "${SIMDE_DIR}" "${S}/port" "${KIT_DIR}/crt" "${KIT_DIR}/model3")
target_compile_definitions(rd_scudrace PRIVATE SCUD_VERSION="${SCUD_VERSION}" R3D_GLES KIT_GLES)
target_compile_options(rd_scudrace PRIVATE -O2 -w $<$<COMPILE_LANGUAGE:CXX>:-std=c++20>)
set_source_files_properties(${S}/audio/snd68k_code.c PROPERTIES COMPILE_OPTIONS "-O1")   # as build_win.sh
target_link_libraries(rd_scudrace EGL GLESv3 dl log m)
message(STATUS "Scud Race module ${SCUD_VERSION}: ${SCUD_DIR}")

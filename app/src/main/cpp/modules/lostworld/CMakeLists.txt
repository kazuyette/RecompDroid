# The Lost World module (librd_lostworld.so), built from the decomp project.
#   LW_DIR         decomp\The Lost World (sources, VERSION)
#   LW_RECOMP_DIR  output of "The Lost World/tools/recomp/regen.sh" (holds out/*.cpp)
#   SIMDE_DIR      simde include dir (the folder that contains x86/avx.h)
#   KIT_DIR        decomp\_kit, default: next to the project folder
file(READ "${LW_DIR}/VERSION" LW_VERSION)
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${LW_DIR}/VERSION")
string(STRIP "${LW_VERSION}" LW_VERSION)
file(GLOB LW_RECOMP_SRC "${LW_RECOMP_DIR}/out/*.cpp")
set(S "${LW_DIR}/src")
if(NOT KIT_DIR)
    get_filename_component(KIT_DIR "${LW_DIR}/../_kit" ABSOLUTE)
endif()
add_library(rd_lostworld SHARED
    ${LW_RECOMP_SRC}
    ${S}/runtime/lw_runtime.cpp ${KIT_DIR}/model3/net/netboard.cpp
    ${S}/port/main_android.cpp ${S}/port/romset.c ${KIT_DIR}/model3/port/m3_zip.c ${KIT_DIR}/model3/runtime/m3_texram.c
    ${KIT_DIR}/model3/r3d/r3d.c ${KIT_DIR}/model3/r3d/r3d_soft.c ${KIT_DIR}/model3/r3d/r3d_gl.c ${KIT_DIR}/model3/r3d/r3d_hd.c ${KIT_DIR}/model3/tilegen/tilegen.c
    ${KIT_DIR}/crt/kit_crt_geom.c
    ${KIT_DIR}/model3/audio/mp2.c ${S}/audio/dsb.c ${KIT_DIR}/model3/audio/scsp.c ${KIT_DIR}/model3/audio/snd_board.c ${S}/audio/snd68k_code.c)
target_include_directories(rd_lostworld PRIVATE "${LW_RECOMP_DIR}/out" "${SIMDE_DIR}" "${S}/port" "${KIT_DIR}/crt" "${KIT_DIR}/model3")
target_compile_definitions(rd_lostworld PRIVATE LW_VERSION="${LW_VERSION}" R3D_GLES KIT_GLES)
target_compile_options(rd_lostworld PRIVATE -O2 -w $<$<COMPILE_LANGUAGE:CXX>:-std=c++20>)
set_source_files_properties(${S}/audio/snd68k_code.c PROPERTIES COMPILE_OPTIONS "-O1")
target_link_libraries(rd_lostworld EGL GLESv3 dl log m)
message(STATUS "The Lost World module ${LW_VERSION}: ${LW_DIR}")

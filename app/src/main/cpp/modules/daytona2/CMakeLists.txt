# Daytona USA 2 module (librd_daytona2.so), built from the decomp project.
#   DT2_DIR          decomp\Daytona USA 2 (sources, VERSION)
#   DT2_RECOMP_DIR   output of "Daytona USA 2/tools/recomp/regen.sh" (holds out/*.cpp)
#   SIMDE_DIR        simde include dir (the folder that contains x86/avx.h)
#   KIT_DIR          decomp\_kit (CRT filter, model3\ = Model 3 code shared by Scud Race and Daytona USA 2), default: next to the Daytona folder
file(READ "${DT2_DIR}/VERSION" DT2_VERSION)
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${DT2_DIR}/VERSION")   # new version -> reconfigure
string(STRIP "${DT2_VERSION}" DT2_VERSION)
file(GLOB DT2_RECOMP_SRC "${DT2_RECOMP_DIR}/out/*.cpp")

set(D "${DT2_DIR}/src")
if(NOT KIT_DIR)
    get_filename_component(KIT_DIR "${DT2_DIR}/../_kit" ABSOLUTE)
endif()
add_library(rd_daytona2 SHARED
    ${DT2_RECOMP_SRC}
    ${D}/runtime/dt2_runtime.cpp ${KIT_DIR}/model3/net/netboard.cpp
    ${D}/port/main_android.cpp ${D}/port/romset.c ${KIT_DIR}/model3/port/m3_zip.c ${KIT_DIR}/model3/runtime/m3_texram.c
    ${KIT_DIR}/model3/r3d/r3d.c ${KIT_DIR}/model3/r3d/r3d_soft.c ${KIT_DIR}/model3/r3d/r3d_gl.c ${KIT_DIR}/model3/r3d/r3d_hd.c ${KIT_DIR}/model3/tilegen/tilegen.c
    ${KIT_DIR}/crt/kit_crt_geom.c
    ${KIT_DIR}/model3/audio/mp2.c ${D}/audio/dsb2.c ${D}/audio/dsb68k_code.c ${KIT_DIR}/model3/audio/scsp.c ${KIT_DIR}/model3/audio/snd_board.c ${D}/audio/snd68k_code.c)
target_include_directories(rd_daytona2 PRIVATE "${DT2_RECOMP_DIR}/out" "${SIMDE_DIR}" "${D}/port" "${D}/audio" "${KIT_DIR}/crt" "${KIT_DIR}/model3")
target_compile_definitions(rd_daytona2 PRIVATE DT2_VERSION="${DT2_VERSION}" R3D_GLES KIT_GLES)
target_compile_options(rd_daytona2 PRIVATE -O2 -w $<$<COMPILE_LANGUAGE:CXX>:-std=c++20>)
target_link_libraries(rd_daytona2 EGL GLESv3 dl log m)
message(STATUS "Daytona USA 2 module ${DT2_VERSION}: ${DT2_DIR}")

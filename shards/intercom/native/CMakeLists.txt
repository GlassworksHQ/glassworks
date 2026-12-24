# The intercom shard's native libraries: one shared libbaresip.so with its modules compiled in, and libintercom.so, the
# JNI bridge the shard's Kotlin calls (jni/intercom.c). baresip's own build (STATIC=ON) makes a static archive and the
# CLI; this links the whole archive and the module objects into one library. build.sh runs it with BARESIP_SRC set.
cmake_minimum_required(VERSION 3.24)
project(glassworks_intercom C)

add_subdirectory(${BARESIP_SRC} baresip)

file(WRITE ${CMAKE_CURRENT_BINARY_DIR}/empty.c "")
add_library(baresip_shared SHARED ${CMAKE_CURRENT_BINARY_DIR}/empty.c)
set_target_properties(baresip_shared PROPERTIES OUTPUT_NAME baresip)
target_link_libraries(baresip_shared PRIVATE "$<LINK_LIBRARY:WHOLE_ARCHIVE,baresip>")

# The test CLI finds libre.so next to itself: an emulator's ARM translation ignores LD_LIBRARY_PATH.
# (The NDK toolchain drops BUILD_RPATH, so the linker gets it directly.)
target_link_options(baresip_exe PRIVATE "LINKER:-rpath,$ORIGIN")

# The JNI bridge, against libbaresip.so and libre.so, with the compile definitions re's headers expect (baresip's
# directory has them).
get_directory_property(BARESIP_DEFS DIRECTORY ${BARESIP_SRC} COMPILE_DEFINITIONS)
add_library(intercom SHARED jni/intercom.c jni/video.c jni/avc.c jni/mediacodec.c jni/turn.c jni/fingerprint.c
  jni/calls.c)
target_compile_definitions(intercom PRIVATE ${BARESIP_DEFS})
target_include_directories(intercom PRIVATE ${BARESIP_SRC}/include ${BARESIP_SRC}/src ${RE_INCLUDE_DIR})
target_link_libraries(intercom PRIVATE baresip_shared ${RE_LIBRARY} log android mediandk)

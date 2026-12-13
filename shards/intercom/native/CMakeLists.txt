# One shared libbaresip.so with its modules compiled in, the form the intercom shard would load. baresip's own build
# (STATIC=ON) makes a static archive and the CLI; this links the whole archive and the module objects into one library.
# build.sh runs it with BARESIP_SRC set.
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

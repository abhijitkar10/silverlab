# The official JPEG XL decoder (libjxl, BSD licence) for browsers, set up as in src/main/cpp/CMakeLists.txt. build.sh runs this.
cmake_minimum_required(VERSION 3.22)
project(silverweb CXX C)
set(CMAKE_CXX_STANDARD 17)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(BUILD_TESTING OFF CACHE BOOL "" FORCE)
foreach(part TOOLS DOXYGEN MANPAGES BENCHMARK EXAMPLES JNI SJPEG OPENEXR VIEWERS PLUGINS JPEGLI JPEGLI_LIBJPEG TRANSCODE_JPEG BOXES DEVTOOLS TCMALLOC)
  set(JPEGXL_ENABLE_${part} OFF CACHE BOOL "" FORCE)
endforeach()
set(JPEGXL_ENABLE_SKCMS ON CACHE BOOL "" FORCE)

include(FetchContent)
FetchContent_Declare(jxl
  GIT_REPOSITORY https://github.com/libjxl/libjxl.git
  GIT_TAG v0.13.0
  GIT_SHALLOW TRUE
  GIT_SUBMODULES third_party/brotli third_party/highway third_party/skcms
  EXCLUDE_FROM_ALL)
FetchContent_MakeAvailable(jxl)

add_library(silverjxl STATIC jxl.cpp)
target_link_libraries(silverjxl PRIVATE jxl_dec)

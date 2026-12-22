cmake_minimum_required(VERSION 3.22.1)
project(localtranslator C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# One library per generation of ARM processors; the best one is chosen on the phone.
set(BUILD_SHARED_LIBS ON)
set(GGML_NATIVE OFF)
set(GGML_BACKEND_DL ON)
set(GGML_CPU_ALL_VARIANTS ON)
set(GGML_LLAMAFILE OFF)
set(GGML_OPENMP OFF)
set(LLAMA_BUILD_COMMON OFF)
set(LLAMA_BUILD_TESTS OFF)
set(LLAMA_BUILD_TOOLS OFF)
set(LLAMA_BUILD_EXAMPLES OFF)
set(LLAMA_BUILD_SERVER OFF)
set(LLAMA_BUILD_APP OFF)

include(FetchContent)
FetchContent_Declare(
    llama
    GIT_REPOSITORY https://github.com/ggml-org/llama.cpp.git
    GIT_TAG 726e634cfb82f96a1c9ff11e77cdb1fd63550fa0
    GIT_SHALLOW FALSE
    GIT_PROGRESS TRUE)
FetchContent_MakeAvailable(llama)

add_library(localtranslator SHARED local_translator.cpp)
if(NOT ANDROID)
    find_package(JNI REQUIRED)
    target_include_directories(localtranslator PRIVATE ${JNI_INCLUDE_DIRS})
endif()
target_link_libraries(localtranslator PRIVATE llama)

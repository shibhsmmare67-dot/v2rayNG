cmake_minimum_required(VERSION 3.22.1)
project(localtranslator C CXX)

# Thai speech models. The runtime itself comes with sherpa-onnx; its version must match these headers.
set(ORT_HEADERS ${CMAKE_BINARY_DIR}/onnxruntime)
foreach(header
    "onnxruntime_c_api.h=b69a133143c0da61782b2b02cc8a620d21ac139231fd211719776d10385135c1"
    "onnxruntime_ep_c_api.h=db86df0f846b8d3bdbf429a5c76c5805293196575ca3c475878612591cd18e51"
    "onnxruntime_error_code.h=5ce3b054e798eced8d14f5b86e98692fd33470463f96194ce0700a2d53dd8721")
    string(REPLACE "=" ";" header ${header})
    list(GET header 0 name)
    list(GET header 1 hash)
    file(DOWNLOAD
        https://raw.githubusercontent.com/microsoft/onnxruntime/v1.28.2/include/onnxruntime/core/session/${name}
        ${ORT_HEADERS}/${name}
        EXPECTED_HASH SHA256=${hash})
endforeach()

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
add_library(rawspeech SHARED raw_speech_model.cpp)
target_include_directories(rawspeech PRIVATE ${ORT_HEADERS})
target_link_libraries(rawspeech PRIVATE ${CMAKE_DL_LIBS})
if(NOT ANDROID)
    find_package(JNI REQUIRED)
    target_include_directories(localtranslator PRIVATE ${JNI_INCLUDE_DIRS})
    target_include_directories(rawspeech PRIVATE ${JNI_INCLUDE_DIRS})
endif()
target_link_libraries(localtranslator PRIVATE llama)

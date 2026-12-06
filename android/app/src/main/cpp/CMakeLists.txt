cmake_minimum_required(VERSION 3.18)
project(mnn_jni)
set(CMAKE_CXX_STANDARD 17)

set(JNI_LIBS ${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI})

foreach(lib MNN MNN_Express llm)
    add_library(${lib} SHARED IMPORTED)
    set_target_properties(${lib} PROPERTIES IMPORTED_LOCATION ${JNI_LIBS}/lib${lib}.so)
endforeach()

add_library(mnn_jni SHARED mnn_jni.cpp)
target_include_directories(mnn_jni PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/mnn_include)
target_link_libraries(mnn_jni PRIVATE llm MNN MNN_Express log)
target_link_options(mnn_jni PRIVATE "-Wl,-z,max-page-size=16384")

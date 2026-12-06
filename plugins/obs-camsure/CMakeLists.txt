cmake_minimum_required(VERSION 3.28...3.30)

include("${CMAKE_CURRENT_SOURCE_DIR}/cmake/common/bootstrap.cmake" NO_POLICY_SCOPE)

project(${_name} VERSION ${_version})

option(ENABLE_FRONTEND_API "Use obs-frontend-api for UI functionality" ON)
option(ENABLE_QT "Use Qt functionality" ON)

include(compilerconfig)
include(defaults)
include(helpers)

add_library(${CMAKE_PROJECT_NAME} MODULE)

find_package(libobs REQUIRED)
target_link_libraries(${CMAKE_PROJECT_NAME} PRIVATE OBS::libobs)

if(ENABLE_FRONTEND_API)
  find_package(obs-frontend-api REQUIRED)
  target_link_libraries(${CMAKE_PROJECT_NAME} PRIVATE OBS::obs-frontend-api)
endif()

if(ENABLE_QT)
  find_package(Qt6 REQUIRED COMPONENTS Widgets Core)
  target_link_libraries(${CMAKE_PROJECT_NAME} PRIVATE Qt6::Core Qt6::Widgets)
  target_compile_options(
    ${CMAKE_PROJECT_NAME}
    PRIVATE $<$<C_COMPILER_ID:Clang,AppleClang>:-Wno-quoted-include-in-framework-header -Wno-comma>
  )
  set_target_properties(
    ${CMAKE_PROJECT_NAME}
    PROPERTIES AUTOMOC ON AUTOUIC ON AUTORCC ON
  )
endif()

if(ENABLE_FRONTEND_API AND ENABLE_QT)
  target_sources(${CMAKE_PROJECT_NAME} PRIVATE src/camera-dock.cpp)
  target_compile_definitions(${CMAKE_PROJECT_NAME} PRIVATE CAMSURE_CAMERA_DOCK)
endif()

target_sources(${CMAKE_PROJECT_NAME} PRIVATE src/plugin-main.cpp src/video-decoder.cpp src/video-session.cpp src/audio-session.cpp src/audio-feed-source.cpp src/opus-decoder.cpp src/receiver-process.cpp src/zoom-control.cpp)
target_link_libraries(${CMAKE_PROJECT_NAME} PRIVATE iphlpapi ws2_32)
list(PREPEND CMAKE_MODULE_PATH "${CMAKE_CURRENT_SOURCE_DIR}/.deps/obs-studio-31.1.1/cmake/finders")
find_package(FFmpeg REQUIRED COMPONENTS avcodec avutil)
target_link_libraries(${CMAKE_PROJECT_NAME} PRIVATE FFmpeg::avcodec FFmpeg::avutil)
# The pinned avcodec binary imports these runtime dependencies even though
# CamSure only decodes H.264. Never replace OBS's own FFmpeg DLLs.
set(camsure_codec_dlls)
foreach(dll avcodec-61.dll avutil-59.dll swresample-5.dll libx264-164.dll zlib.dll)
  find_file(camsure_${dll} NAMES ${dll} PATH_SUFFIXES bin REQUIRED)
  list(APPEND camsure_codec_dlls "${camsure_${dll}}")
endforeach()
add_custom_command(TARGET ${CMAKE_PROJECT_NAME} POST_BUILD
  COMMAND ${CMAKE_COMMAND} -E copy_if_different ${camsure_codec_dlls} "$<TARGET_FILE_DIR:${CMAKE_PROJECT_NAME}>")
install(FILES ${camsure_codec_dlls} DESTINATION "obs-camsure/bin/64bit")
foreach(license FFmpeg x264 zlib)
  install(DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}/.deps/obs-deps-2025-07-11-x64/licenses/${license}/"
    DESTINATION "obs-camsure/data/licenses/${license}")
endforeach()
target_compile_definitions(${CMAKE_PROJECT_NAME} PRIVATE NOMINMAX)

set_target_properties_plugin(${CMAKE_PROJECT_NAME} PROPERTIES OUTPUT_NAME ${_name})

target_compile_features(${CMAKE_PROJECT_NAME} PRIVATE cxx_std_17)

option(CAMSURE_BUILD_TESTS "Build the libobs lifecycle integration probe" OFF)
if(CAMSURE_BUILD_TESTS)
  add_executable(camsure-dock-model-test tests/dock-model.cpp)
  target_include_directories(camsure-dock-model-test PRIVATE src)
  target_compile_features(camsure-dock-model-test PRIVATE cxx_std_17)
  add_executable(camsure-scene-overrides-test tests/scene-overrides.cpp)
  target_include_directories(camsure-scene-overrides-test PRIVATE src)
  target_compile_features(camsure-scene-overrides-test PRIVATE cxx_std_17)
  add_executable(camsure-audio-converter-test tests/audio-converter.cpp)
  target_include_directories(camsure-audio-converter-test PRIVATE src)
  target_compile_features(camsure-audio-converter-test PRIVATE cxx_std_17)
  add_executable(camsure-opus-audio-test tests/opus-audio.cpp src/opus-decoder.cpp)
  target_include_directories(camsure-opus-audio-test PRIVATE src)
  target_compile_definitions(camsure-opus-audio-test PRIVATE NOMINMAX)
  target_compile_features(camsure-opus-audio-test PRIVATE cxx_std_17)
  target_link_libraries(camsure-opus-audio-test PRIVATE FFmpeg::avcodec FFmpeg::avutil)
  add_custom_command(TARGET camsure-opus-audio-test POST_BUILD
    COMMAND ${CMAKE_COMMAND} -E copy_if_different ${camsure_codec_dlls} "$<TARGET_FILE_DIR:camsure-opus-audio-test>")
  add_executable(camsure-audio-clock-test tests/audio-clock.cpp)
  target_include_directories(camsure-audio-clock-test PRIVATE src)
  target_compile_features(camsure-audio-clock-test PRIVATE cxx_std_17)
  add_executable(camsure-audio-feed-bus-test tests/audio-feed-bus.cpp)
  target_include_directories(camsure-audio-feed-bus-test PRIVATE src)
  target_compile_features(camsure-audio-feed-bus-test PRIVATE cxx_std_17)
  add_executable(camsure-receiver-process-test tests/receiver-process.cpp src/receiver-process.cpp)
  target_include_directories(camsure-receiver-process-test PRIVATE src)
  target_compile_definitions(camsure-receiver-process-test PRIVATE NOMINMAX)
  target_compile_features(camsure-receiver-process-test PRIVATE cxx_std_17)
  target_link_libraries(camsure-receiver-process-test PRIVATE iphlpapi ws2_32)
  add_executable(camsure-decoder-test tests/decoder.cpp src/video-decoder.cpp)
  target_include_directories(camsure-decoder-test PRIVATE src)
  target_compile_definitions(camsure-decoder-test PRIVATE NOMINMAX)
  target_compile_features(camsure-decoder-test PRIVATE cxx_std_17)
  target_link_libraries(camsure-decoder-test PRIVATE mfplat mf mfuuid wmcodecdspuuid ole32 oleaut32)
  target_link_libraries(camsure-decoder-test PRIVATE FFmpeg::avcodec FFmpeg::avutil)
  add_custom_command(TARGET camsure-decoder-test POST_BUILD
    COMMAND ${CMAKE_COMMAND} -E copy_if_different ${camsure_codec_dlls} "$<TARGET_FILE_DIR:camsure-decoder-test>")
  add_executable(camsure-lifecycle-test tests/lifecycle.cpp)
  target_link_libraries(camsure-lifecycle-test PRIVATE OBS::libobs)
  target_compile_features(camsure-lifecycle-test PRIVATE cxx_std_17)
  if(ENABLE_FRONTEND_API AND ENABLE_QT)
    target_compile_definitions(camsure-lifecycle-test PRIVATE CAMSURE_CAMERA_DOCK)
  endif()
endif()

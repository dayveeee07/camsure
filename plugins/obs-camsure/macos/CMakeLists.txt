cmake_minimum_required(VERSION 3.28)

option(CAMSURE_MAC_PROTOCOL_TEST_ONLY "Build the Wi-Fi protocol probe without the macOS SDK" OFF)
option(CAMSURE_MAC_ENABLE_DOCK "Build the CamSure Qt Dock for macOS OBS" ON)
if(NOT CAMSURE_MAC_PROTOCOL_TEST_ONLY)
  set(CMAKE_OSX_ARCHITECTURES "x86_64" CACHE STRING "CamSure Wi-Fi release architecture")
  set(CMAKE_OSX_DEPLOYMENT_TARGET "13.0" CACHE STRING "CamSure Wi-Fi release minimum macOS")
endif()
project(CamSureMac VERSION 1.0.0 LANGUAGES CXX)

include(CTest)
if(BUILD_TESTING)
  add_executable(camsure-mac-wireless-test wireless-video.cpp wireless-audio.cpp control-v2.cpp wireless-video-test.cpp)
  target_compile_features(camsure-mac-wireless-test PRIVATE cxx_std_17)
  add_test(NAME camsure-mac-wireless COMMAND camsure-mac-wireless-test)
endif()
if(CAMSURE_MAC_PROTOCOL_TEST_ONLY)
  return()
endif()
if(NOT APPLE)
  message(FATAL_ERROR "The CamSure macOS bundle needs Apple's SDK. Use CAMSURE_MAC_PROTOCOL_TEST_ONLY for the host probe.")
endif()

set(CAMSURE_OBS_APP "/Applications/OBS.app" CACHE PATH "Installed OBS Studio app")
set(CAMSURE_OBS_SOURCE "" CACHE PATH "Optional source tree matching the installed OBS version")
include(FetchContent)
set(obs_frameworks "${CAMSURE_OBS_APP}/Contents/Frameworks")
find_library(obs_lib NAMES libobs obs PATHS "${obs_frameworks}" NO_DEFAULT_PATH REQUIRED)
execute_process(
  COMMAND /usr/libexec/PlistBuddy -c "Print :CFBundleShortVersionString" "${CAMSURE_OBS_APP}/Contents/Info.plist"
  OUTPUT_VARIABLE obs_version OUTPUT_STRIP_TRAILING_WHITESPACE COMMAND_ERROR_IS_FATAL ANY
)
if(NOT CAMSURE_OBS_SOURCE)
  if(NOT obs_version MATCHES "^[0-9]+\\.[0-9]+\\.[0-9]+$")
    message(FATAL_ERROR "Could not infer an OBS release tag for '${obs_version}'. Set CAMSURE_OBS_SOURCE.")
  endif()
  FetchContent_Declare(obs_headers
    URL "https://github.com/obsproject/obs-studio/archive/refs/tags/${obs_version}.tar.gz"
    SOURCE_SUBDIR camsure-headers-only
    TLS_VERIFY TRUE
  )
  FetchContent_MakeAvailable(obs_headers)
  set(CAMSURE_OBS_SOURCE "${obs_headers_SOURCE_DIR}")
endif()
FetchContent_Declare(simde_headers
  URL "https://codeload.github.com/simd-everywhere/simde/tar.gz/refs/tags/v0.8.2"
  URL_HASH SHA256=ed2a3268658f2f2a9b5367628a85ccd4cf9516460ed8604eed369653d49b25fb
  SOURCE_SUBDIR camsure-headers-only
  TLS_VERIFY TRUE
)
FetchContent_MakeAvailable(simde_headers)

set(obs_headers_dir "${CAMSURE_OBS_SOURCE}/libobs")
set(OBS_RELEASE_CANDIDATE 0)
set(OBS_BETA 0)
configure_file("${obs_headers_dir}/obsconfig.h.in" "${CMAKE_CURRENT_BINARY_DIR}/obsconfig.h" @ONLY)
set(simde_license "${CMAKE_CURRENT_BINARY_DIR}/LICENSE-SIMDe")
configure_file("${simde_headers_SOURCE_DIR}/COPYING" "${simde_license}" COPYONLY)
set_source_files_properties("${simde_license}" PROPERTIES MACOSX_PACKAGE_LOCATION Resources)

add_library(obs-camsure MODULE macos-camera.cpp wireless-video.cpp wireless-audio.cpp control-v2.cpp ../src/audio-feed-source.cpp "${simde_license}")
target_compile_features(obs-camsure PRIVATE cxx_std_17)
target_include_directories(obs-camsure SYSTEM PRIVATE
  "${obs_headers_dir}" "${CMAKE_CURRENT_BINARY_DIR}" "${simde_headers_SOURCE_DIR}")
target_include_directories(obs-camsure PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/../src")
if(CAMSURE_MAC_ENABLE_DOCK)
  find_library(obs_frontend_lib NAMES obs-frontend-api obs-frontend-api.dylib libobs-frontend-api.1.dylib
    PATHS "${obs_frameworks}" NO_DEFAULT_PATH REQUIRED)
  find_path(obs_frontend_headers obs-frontend-api.h
    PATHS "${CAMSURE_OBS_SOURCE}/frontend/api" "${CAMSURE_OBS_SOURCE}/UI/obs-frontend-api" NO_DEFAULT_PATH REQUIRED)
  find_package(Qt6 REQUIRED COMPONENTS Widgets Core)
  target_sources(obs-camsure PRIVATE ../src/camera-dock.cpp)
  target_include_directories(obs-camsure SYSTEM PRIVATE "${obs_frontend_headers}")
  target_compile_definitions(obs-camsure PRIVATE CAMSURE_CAMERA_DOCK)
  target_link_libraries(obs-camsure PRIVATE "${obs_frontend_lib}" Qt6::Widgets Qt6::Core)
endif()
# macOS exports Bonjour's DNSService APIs through the default system library.
# Pass libobs directly to the linker. The OBS app contains runtime-only Qt
# frameworks that must not shadow the SDK frameworks during header lookup.
if(IS_DIRECTORY "${obs_lib}")
  get_filename_component(obs_framework_name "${obs_lib}" NAME_WE)
  set(obs_lib "${obs_lib}/${obs_framework_name}")
endif()
target_link_options(obs-camsure PRIVATE "LINKER:${obs_lib}")
foreach(framework CoreFoundation CoreMedia CoreVideo SystemConfiguration VideoToolbox AudioToolbox)
  find_library(camsure_${framework} NAMES ${framework} REQUIRED)
  target_link_libraries(obs-camsure PRIVATE "${camsure_${framework}}")
endforeach()

set_target_properties(obs-camsure PROPERTIES
  BUNDLE TRUE
  BUNDLE_EXTENSION "plugin"
  PREFIX ""
  SUFFIX ""
  CXX_VISIBILITY_PRESET hidden
  VISIBILITY_INLINES_HIDDEN YES
  BUILD_WITH_INSTALL_RPATH YES
  INSTALL_RPATH "@executable_path/../Frameworks"
  MACOSX_BUNDLE_GUI_IDENTIFIER "local.camsure.obs-plugin"
  MACOSX_BUNDLE_INFO_PLIST "${CMAKE_CURRENT_SOURCE_DIR}/Info.plist.in"
)
add_custom_command(TARGET obs-camsure POST_BUILD
  COMMAND /usr/bin/codesign --force --sign - "$<TARGET_BUNDLE_DIR:obs-camsure>"
  VERBATIM
)
install(TARGETS obs-camsure LIBRARY DESTINATION . BUNDLE DESTINATION .)

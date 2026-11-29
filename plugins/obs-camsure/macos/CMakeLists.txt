cmake_minimum_required(VERSION 3.28)

option(CAMSURE_MAC_PROTOCOL_TEST_ONLY "Build the Wi-Fi protocol probe without the macOS SDK" OFF)
if(NOT CAMSURE_MAC_PROTOCOL_TEST_ONLY)
  set(CMAKE_OSX_ARCHITECTURES "x86_64" CACHE STRING "CamSure Wi-Fi beta architecture")
  set(CMAKE_OSX_DEPLOYMENT_TARGET "13.0" CACHE STRING "CamSure Wi-Fi beta minimum macOS")
endif()
project(CamSureMac LANGUAGES CXX)

include(CTest)
if(BUILD_TESTING)
  add_executable(camsure-mac-wireless-test wireless-video.cpp wireless-video-test.cpp)
  target_compile_features(camsure-mac-wireless-test PRIVATE cxx_std_17)
  add_test(NAME camsure-mac-wireless COMMAND camsure-mac-wireless-test)
endif()
if(CAMSURE_MAC_PROTOCOL_TEST_ONLY)
  return()
endif()
if(NOT APPLE)
  message(FATAL_ERROR "The CamSure macOS bundle needs Apple's SDK. Use CAMSURE_MAC_PROTOCOL_TEST_ONLY for the host probe.")
endif()

set(CAMSURE_OBS_APP "/Applications/OBS.app" CACHE PATH "Installed Intel OBS Studio app")
set(CAMSURE_OBS_SOURCE "" CACHE PATH "Optional source tree matching the installed OBS version")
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
  include(FetchContent)
  FetchContent_Declare(obs_headers
    URL "https://github.com/obsproject/obs-studio/archive/refs/tags/${obs_version}.tar.gz"
    SOURCE_SUBDIR camsure-headers-only
    TLS_VERIFY TRUE
  )
  FetchContent_MakeAvailable(obs_headers)
  set(CAMSURE_OBS_SOURCE "${obs_headers_SOURCE_DIR}")
endif()
set(obs_headers_dir "${CAMSURE_OBS_SOURCE}/libobs")
set(OBS_RELEASE_CANDIDATE 0)
set(OBS_BETA 0)
configure_file("${obs_headers_dir}/obsconfig.h.in" "${CMAKE_CURRENT_BINARY_DIR}/obsconfig.h" @ONLY)

add_library(obs-camsure MODULE macos-camera.cpp wireless-video.cpp)
target_compile_features(obs-camsure PRIVATE cxx_std_17)
target_include_directories(obs-camsure SYSTEM PRIVATE "${obs_headers_dir}" "${CMAKE_CURRENT_BINARY_DIR}")
target_link_libraries(obs-camsure PRIVATE "${obs_lib}" dns_sd)
foreach(framework CoreFoundation CoreMedia CoreVideo SystemConfiguration VideoToolbox)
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

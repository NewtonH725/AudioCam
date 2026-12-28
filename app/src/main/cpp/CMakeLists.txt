cmake_minimum_required(VERSION 3.22.1)
project(audiocam_uac LANGUAGES CXX)

add_library(
    audiocam_uac
    SHARED
    usb_uac_iso.cpp
)

target_compile_features(audiocam_uac PRIVATE cxx_std_17)

find_library(log-lib log)

target_link_libraries(
    audiocam_uac
    ${log-lib}
)

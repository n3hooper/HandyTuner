cmake_minimum_required(VERSION 3.22.1)
project(odin_mapping LANGUAGES C)

add_library(odin_mapping SHARED odin_mapping.c)
target_compile_features(odin_mapping PRIVATE c_std_11)
target_compile_options(odin_mapping PRIVATE -Wall -Wextra -Werror)
target_link_options(odin_mapping PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384")
target_link_libraries(odin_mapping PRIVATE log)

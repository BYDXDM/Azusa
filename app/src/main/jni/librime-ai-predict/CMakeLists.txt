project(rime-ai-predict)
cmake_minimum_required(VERSION 3.10)

aux_source_directory(src ai_predict_src)

add_library(rime-ai-predict-objs OBJECT ${ai_predict_src})
if(BUILD_SHARED_LIBS)
  set_target_properties(rime-ai-predict-objs
    PROPERTIES
    POSITION_INDEPENDENT_CODE ON)
endif()

set(plugin_name rime-ai-predict PARENT_SCOPE)
set(plugin_objs $<TARGET_OBJECTS:rime-ai-predict-objs> PARENT_SCOPE)
set(plugin_deps ${rime_library} PARENT_SCOPE)
set(plugin_modules "ai_predict" PARENT_SCOPE)

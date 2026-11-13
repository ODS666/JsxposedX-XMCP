cmake_minimum_required(VERSION 3.22.1)
project(so_analysis)

include(FetchContent)

# ---------------------------------------------------------------------------
# capstone 来源优先级（省掉每次 configure 都去 GitHub clone + 全量编译的 6~7 分钟）：
#   1. -DCAPSTONE_LIB_DIR=...   预编译静态库目录（含 libcapstone.a + include/），CI 缓存它
#   2. -DCAPSTONE_SOURCE_DIR=... 本地源码，走源码编译
#   3. third_party/capstone      仓库内子模块
#   4. FetchContent 在线拉取     兜底
# ---------------------------------------------------------------------------
set(_capstone_local "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/capstone")

if(DEFINED CAPSTONE_LIB_DIR AND EXISTS "${CAPSTONE_LIB_DIR}/${ANDROID_ABI}/libcapstone.a")
    message(STATUS "capstone: 使用预编译库 ${CAPSTONE_LIB_DIR}/${ANDROID_ABI}")
    add_library(capstone STATIC IMPORTED)
    set_target_properties(capstone PROPERTIES
        IMPORTED_LOCATION "${CAPSTONE_LIB_DIR}/${ANDROID_ABI}/libcapstone.a"
        INTERFACE_INCLUDE_DIRECTORIES "${CAPSTONE_LIB_DIR}/include"
    )
    set(_capstone_includes "${CAPSTONE_LIB_DIR}/include")
else()
    set(_capstone_dir "")
    if(DEFINED CAPSTONE_SOURCE_DIR AND EXISTS "${CAPSTONE_SOURCE_DIR}/CMakeLists.txt")
        set(_capstone_dir "${CAPSTONE_SOURCE_DIR}")
        message(STATUS "capstone: 使用预置源码 ${_capstone_dir}")
    elseif(EXISTS "${_capstone_local}/CMakeLists.txt")
        set(_capstone_dir "${_capstone_local}")
        message(STATUS "capstone: 使用仓库内源码 ${_capstone_dir}")
    endif()

    set(CAPSTONE_ARCHITECTURE_DEFAULT OFF)
    set(CAPSTONE_ARM_SUPPORT ON)
    set(CAPSTONE_ARM64_SUPPORT ON)
    set(CAPSTONE_X86_SUPPORT OFF)
    set(CAPSTONE_MIPS_SUPPORT OFF)
    set(CAPSTONE_PPC_SUPPORT OFF)
    set(CAPSTONE_SPARC_SUPPORT OFF)
    set(CAPSTONE_SYSZ_SUPPORT OFF)
    set(CAPSTONE_XCORE_SUPPORT OFF)
    set(CAPSTONE_M68K_SUPPORT OFF)
    set(CAPSTONE_TMS320C64X_SUPPORT OFF)
    set(CAPSTONE_M680X_SUPPORT OFF)
    set(CAPSTONE_EVM_SUPPORT OFF)
    set(CAPSTONE_BUILD_STATIC ON)
    set(CAPSTONE_BUILD_SHARED OFF)
    set(CAPSTONE_BUILD_TESTS OFF)
    set(CAPSTONE_BUILD_CSTOOL OFF)

    if(_capstone_dir)
        add_subdirectory(${_capstone_dir} ${CMAKE_BINARY_DIR}/capstone EXCLUDE_FROM_ALL)
        set(_capstone_includes "${_capstone_dir}/include")
    else()
        FetchContent_Declare(
            capstone
            GIT_REPOSITORY https://github.com/capstone-engine/capstone.git
            GIT_TAG        5.0.1
            GIT_SHALLOW    TRUE
        )
        FetchContent_MakeAvailable(capstone)
        set(_capstone_includes "${capstone_SOURCE_DIR}/include")
    endif()
endif()

set(LIEF_PREBUILT_DIR ${CMAKE_SOURCE_DIR}/../jniLibs/lief/${ANDROID_ABI})
set(LIEF_LIB ${LIEF_PREBUILT_DIR}/libLIEF.a)

# 只保留 so_analysis（SO 文件解析）。
# memory_tool（内存扫描/指针链/断点，即「GG 修改器」同类能力）已从 App 剥离，
# 它的 12 个 .cpp 与 keystone 依赖一并移除，构建更快、包体更小。
if(EXISTS ${LIEF_LIB})
    add_library(LIEF STATIC IMPORTED)
    set_target_properties(LIEF PROPERTIES
        IMPORTED_LOCATION ${LIEF_LIB}
        INTERFACE_INCLUDE_DIRECTORIES ${CMAKE_SOURCE_DIR}/../jniLibs/lief/include
    )

    add_library(so_analysis SHARED
        so_analysis_jni.cpp
    )

    target_include_directories(so_analysis PRIVATE
        ${CMAKE_SOURCE_DIR}/../jniLibs/lief/include
        ${_capstone_includes}
    )

    target_link_libraries(so_analysis
        LIEF
        capstone
        android
        log
        z
    )

    target_compile_options(so_analysis PRIVATE
        -fexceptions
        -frtti
        -std=c++17
    )
else()
    message(STATUS "LIEF not found for ${ANDROID_ABI}, skipping so_analysis")
endif()

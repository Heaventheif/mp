execute_process(COMMAND "${READELF}" -d "${LIB}"
    OUTPUT_VARIABLE dynamic RESULT_VARIABLE status)
if(NOT status EQUAL 0)
    message(FATAL_ERROR "readelf failed on ${LIB}")
endif()
if(NOT dynamic MATCHES "NEEDED[^\n]*\\[libc\\.so\\]")
    message(FATAL_ERROR "${LIB} does not depend on libc.so (libc is linked statically)")
endif()

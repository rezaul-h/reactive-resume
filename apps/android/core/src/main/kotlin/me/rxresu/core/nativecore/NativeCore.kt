package me.rxresu.core.nativecore

class NativeCore {
    companion object {
        init {
            System.loadLibrary("native_core")
        }

        /** 0 when the engine fails to start. */
        @JvmStatic external fun nativeNew(): Long

        /**
         * Returns
         * [json: ByteArray?, error: String?, name0: String, data0: ByteArray, name1, data1, …].
         */
        @JvmStatic
        external fun nativeCall(
            handle: Long,
            method: String,
            json: ByteArray,
            blobNames: Array<String>,
            blobData: Array<ByteArray>,
        ): Array<Any?>

        @JvmStatic external fun nativeFree(handle: Long)
    }
}

package io.github.takusan23.hdrvideotoultrahdr

object LibUltraHdr {

    // 実装は C++ へ
    external fun createUltraHdr(width: Int, height: Int, rgba1010102PixelPath: String, resultPath: String)

    // C++ コードをロードする
    // 実装が書かれている C++ ファイル名
    init {
        System.loadLibrary("hdrvideotoultrahdr")
    }

}
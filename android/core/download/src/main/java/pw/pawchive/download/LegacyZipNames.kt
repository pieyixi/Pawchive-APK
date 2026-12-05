package pw.pawchive.download

import java.nio.charset.Charset

internal fun legacyZipCharsets(): List<Charset> =
    listOf("GB18030", "windows-31j", "Big5", "x-windows-949", "EUC-KR", "IBM437", "windows-1252")
        .filter(Charset::isSupported).map(Charset::forName)

private const val CommonHan =
    "的一是在不了有人我他她们們个個中用大上小为為这這文作作品文件日語语日本繁體体檔档案" +
        "图圖片画畫张張原预預览覽角角色封面動漫动漫合合集插繪绘无無修正专專辑輯資资料料" +
        "剧劇集视频視頻压壓缩縮后後发發新旧舊目錄录高品質质清版新版素材年月分前後限定学校學校" +
        "写寫真青空風风景设設定表情差分衣服下載下载音声聲楽樂同人解說说明說明完成未使用追加公開"
private const val CommonHangul = "한글한국어사진이미지파일작품자료표지다운로드번호작가미리보기만화그림원본영상"
private const val WesternAccents = "àáâãäåçèéêëìíîïñòóôõöùúûüýÿœæß"

// Untagged legacy ZIP names can decode under several charsets. Prefer legible
// script over the punctuation, isolated accents and rare characters of mojibake.
internal fun zipNameScore(name: String): Int = name.indices.sumOf { index ->
    val char = name[index]
    when {
        char.code < 32 || char.code in 127..159 || char == '\uFFFD' -> -12
        char.code < 127 -> 0
        char in CommonHan -> 5
        char in CommonHangul -> 5
        char in 'ぁ'..'ゖ' || char in 'ァ'..'ヺ' || char == 'ー' -> 4
        char in '一'..'鿿' || char in '가'..'힣' -> 1
        char.lowercaseChar() in WesternAccents ->
            if (name.getOrNull(index - 1).isAsciiLetter() || name.getOrNull(index + 1).isAsciiLetter()) 5 else -3
        char in "　、。・「」『』【】（）！～…é" -> 0
        char in '｡'..'ﾟ' -> -3
        char in '─'..'▟' || char in '\uE000'..'\uF8FF' || !Character.isDefined(char) -> -10
        else -> -4
    }
}

private fun Char?.isAsciiLetter(): Boolean = this != null && (this in 'a'..'z' || this in 'A'..'Z')

package com.kizuna.shared.validation;

public final class NameValues {
  private NameValues() {}

  /**
   * 一意索引で比べる名前から前後の空白を落とす。{@code strip()} が残すノーブレークスペースも見た目では空白と見分けられず、
   * 貼り付けた名前に付いたまま別の名前として通るので、同じ扱いにする。
   */
  public static String trimmed(String name) {
    int start = 0;
    int end = name.length();
    while (start < end && isSpace(name.charAt(start))) start++;
    while (end > start && isSpace(name.charAt(end - 1))) end--;
    return name.substring(start, end);
  }

  private static boolean isSpace(char c) {
    return Character.isWhitespace(c) || Character.isSpaceChar(c);
  }
}

//! 分页前的全局排序；主键与 Android 的 SearchSort / FileType 一致。

use std::cmp::Ordering;

#[derive(Debug, Copy, Clone, PartialEq, Eq, serde::Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum SortKey {
    NaturalName,
    NameLength,
    Modified,
    Size,
    Type,
    Extension,
    Path,
    Original,
}

#[derive(Copy, Clone)]
pub struct SortItem<'a> {
    pub name: &'a str,
    pub path: &'a str,
    pub size: i64,
    pub mtime: i64,
    pub folder: bool,
}

pub fn compare(key: SortKey, descending: bool, a: SortItem<'_>, b: SortItem<'_>) -> Ordering {
    let order = match key {
        SortKey::NaturalName => natural(a.name, b.name),
        SortKey::NameLength => utf16_len(a.name)
            .cmp(&utf16_len(b.name))
            .then_with(|| lowercase_cmp(a.name, b.name)),
        SortKey::Modified => a.mtime.cmp(&b.mtime),
        SortKey::Size => a.size.cmp(&b.size),
        SortKey::Type => file_type(a).cmp(&file_type(b)),
        SortKey::Extension => lowercase_cmp(extension(a), extension(b)),
        SortKey::Path => natural(a.path, b.path),
        SortKey::Original => return original(a, b),
    };
    tie_break(order, descending, a, b)
}

pub(crate) fn compare_ascii_length(
    descending: bool,
    a: SortItem<'_>,
    b: SortItem<'_>,
    lower_a: &str,
    lower_b: &str,
) -> Ordering {
    let order = lower_a
        .len()
        .cmp(&lower_b.len())
        .then_with(|| lower_a.cmp(lower_b));
    tie_break(order, descending, a, b)
}

fn tie_break(order: Ordering, descending: bool, a: SortItem<'_>, b: SortItem<'_>) -> Ordering {
    // 只反转主键。并列项保持引擎原序，不能随遍历顺序或翻页改变。
    let order = if descending { order.reverse() } else { order };
    order.then_with(|| original(a, b))
}

fn original(a: SortItem<'_>, b: SortItem<'_>) -> Ordering {
    a.name
        .len()
        .cmp(&b.name.len())
        .then_with(|| b.mtime.cmp(&a.mtime))
        .then_with(|| a.path.cmp(b.path))
}

fn utf16_len(s: &str) -> usize {
    if s.is_ascii() {
        s.len()
    } else {
        s.encode_utf16().count()
    }
}

// 按 JVM 的 UTF-16 码元顺序比较。单码元不会与代理对共用首码元。
fn utf16_key(c: char) -> [u16; 2] {
    let mut key = [0; 2];
    c.encode_utf16(&mut key);
    key
}

fn lowercase_cmp(a: &str, b: &str) -> Ordering {
    if a == b {
        return Ordering::Equal;
    }
    if a.is_ascii() && b.is_ascii() {
        let lower = |c: u8| c.to_ascii_lowercase();
        return a.bytes().map(lower).cmp(b.bytes().map(lower));
    }
    // String.lowercase() 允许展开（如 İ）；仅 Σ 的词尾形式需要整串上下文。
    if a.contains('Σ') || b.contains('Σ') {
        return a
            .to_lowercase()
            .encode_utf16()
            .cmp(b.to_lowercase().encode_utf16());
    }
    let lower = |c: char| c.to_lowercase().map(utf16_key);
    a.chars().flat_map(lower).cmp(b.chars().flat_map(lower))
}

fn natural(a: &str, b: &str) -> Ordering {
    let (mut a, mut b) = (a, b);
    while let (Some(x), Some(y)) = (a.chars().next(), b.chars().next()) {
        if x.is_ascii_digit() && y.is_ascii_digit() {
            let x = take_number(&mut a);
            let y = take_number(&mut b);
            let order = x.len().cmp(&y.len()).then_with(|| x.cmp(y));
            if order != Ordering::Equal {
                return order;
            }
            continue;
        }
        if x != y {
            let order = lowercase_char(x).cmp(&lowercase_char(y));
            if order != Ordering::Equal {
                return order;
            }
        }
        a = &a[x.len_utf8()..];
        b = &b[y.len_utf8()..];
    }
    // 至少一方为空，只须判断另一方是否还有剩余。
    a.len().cmp(&b.len())
}

// Kotlin Char.lowercaseChar() 只映射单个码元，不做展开或代理对转换。
fn lowercase_char(c: char) -> [u16; 2] {
    if c.is_ascii() {
        [c.to_ascii_lowercase() as u16, 0]
    } else if c.len_utf16() == 1 {
        utf16_key(c.to_lowercase().next().unwrap_or(c))
    } else {
        utf16_key(c)
    }
}

fn take_number<'a>(s: &mut &'a str) -> &'a str {
    let len = s.bytes().take_while(u8::is_ascii_digit).count();
    let (digits, rest) = s.split_at(len);
    *s = rest;
    digits.trim_start_matches('0')
}

fn extension(item: SortItem<'_>) -> &str {
    if !item.folder
        && let Some((stem, ext)) = item.name.rsplit_once('.')
        && !stem.is_empty()
    {
        ext
    } else {
        ""
    }
}

// 序号及扩展名集合与 FileType.kt 的声明顺序同步，Office 子类分别成组。
fn file_type(item: SortItem<'_>) -> u8 {
    const OTHER: u8 = 10;
    if item.folder {
        return 0;
    }
    // 现有类型的扩展名最长 4 个 ASCII 字符，不必分配小写字符串。
    let mut buf = [0; 4];
    let mut len = 0;
    for c in extension(item).chars().flat_map(char::to_lowercase) {
        if !c.is_ascii() || len == buf.len() {
            return OTHER;
        }
        buf[len] = c as u8;
        len += 1;
    }
    match &buf[..len] {
        b"mp4" | b"avi" | b"mkv" | b"mov" | b"3gp" | b"flv" | b"wmv" | b"webm" | b"m4v" | b"ts" => {
            1
        }
        b"mp3" | b"flac" | b"wav" | b"aac" | b"ogg" | b"m4a" | b"wma" | b"ape" | b"mid" => 2,
        b"jpg" | b"jpeg" | b"png" | b"gif" | b"webp" | b"bmp" | b"heic" | b"heif" | b"svg" => 3,
        b"doc" | b"docx" | b"wps" | b"txt" | b"md" | b"html" => 4,
        b"xls" | b"xlsx" | b"csv" => 5,
        b"ppt" | b"pptx" => 6,
        b"pdf" | b"xml" => 7,
        b"zip" | b"rar" | b"7z" | b"tar" | b"gz" | b"bz2" | b"xz" => 8,
        b"apk" | b"apks" | b"xapk" | b"aab" => 9,
        _ => OTHER,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use Ordering::{Equal, Greater, Less};
    use SortKey::*;

    fn item(name: &str) -> SortItem<'_> {
        SortItem {
            name,
            path: name,
            size: 0,
            mtime: 0,
            folder: false,
        }
    }

    #[test]
    fn natural_compares_each_ascii_run_without_integer_conversion() {
        let huge = format!("卷2-{}", "9".repeat(512));
        let larger = format!("卷02-1{}", "0".repeat(512));
        assert_eq!(natural(&huge, &larger), Less);
        assert_eq!(natural("a000x0002", "A0X2"), Equal);
        assert_eq!(natural("a02x9", "a2x10"), Less);
        assert_eq!(natural("a02x11", "a2x10"), Greater);
        assert_eq!(natural("a02", "a2x"), Less);
        assert_eq!(natural("２", "10"), Greater);
        assert_eq!(compare(Path, true, item("/d2/z"), item("/d10/a")), Greater);
    }

    #[test]
    fn kotlin_lengths_and_case_mappings_are_utf16_based() {
        assert_eq!(compare(NameLength, false, item("中"), item("aa")), Less);
        assert_eq!(compare(NameLength, false, item("😀"), item("zz")), Greater);
        assert_eq!(compare(NameLength, false, item("😀"), item("aaa")), Less);
        assert_eq!(natural("😀", "\u{e000}"), Less);
        assert_eq!(lowercase_cmp("😀", "\u{e000}"), Less);
        assert_eq!(natural("İ", "i"), Equal);
        assert_eq!(lowercase_cmp("İ", "i"), Greater);
        assert_eq!(lowercase_cmp("ΟΣ", "ος"), Equal);
        assert_eq!(natural("𐐀", "𐐨"), Less);
        assert_eq!(lowercase_cmp("𐐀", "𐐨"), Equal);
    }

    #[test]
    fn extension_and_file_type_follow_android_groups() {
        let folder = SortItem {
            folder: true,
            ..item("dir.jpg")
        };
        for hit in [folder, item(".env"), item("README"), item("file.")] {
            assert_eq!(extension(hit), "");
        }
        assert_eq!(extension(item(".a.tar.GZ")), "GZ");
        assert_eq!(
            compare(Extension, false, item("b.TXT"), item("a.txt")),
            Greater
        );
        assert_eq!(file_type(folder), 0);
        let samples = [
            "a.WEBM",
            "a.mid",
            "a.heic",
            "a.md",
            "a.XLSX",
            "a.ppt",
            "a.xml",
            "a.tar.gz",
            "a.apks",
            "a.unknown",
        ];
        for (i, name) in samples.into_iter().enumerate() {
            assert_eq!(file_type(item(name)), (i + 1) as u8, "{name}");
        }
        assert_eq!(file_type(item(".mp4")), 10);
        assert_eq!(file_type(item("a.png")), file_type(item("a.JPG")));
    }

    #[test]
    fn original_and_ties_never_reverse_or_depend_on_input_order() {
        let a = SortItem {
            path: "/a/aa",
            mtime: 1,
            ..item("aa")
        };
        let b = SortItem {
            path: "/b/aa",
            mtime: 2,
            ..a
        };
        let c = SortItem { path: "/c/aa", ..b };
        for descending in [false, true] {
            assert_eq!(compare(Original, descending, a, item("中")), Less);
            assert_eq!(
                compare(NaturalName, descending, item("a2"), item("A02")),
                Less
            );
            assert_eq!(compare(Path, descending, item("/A"), item("/a")), Less);
            assert_eq!(compare(Modified, descending, b, c), Less);
            for key in [Original, NameLength, NaturalName, Size, Type, Extension] {
                let mut hits = [c, a, b];
                hits.sort_unstable_by(|&x, &y| compare(key, descending, x, y));
                assert_eq!(hits.map(|h| h.path), [b.path, c.path, a.path]);
            }
        }
        assert_eq!(compare(Modified, false, a, b), Less);
        assert_eq!(compare(Modified, true, a, b), Greater);
        let big = SortItem {
            size: i64::MAX,
            ..a
        };
        assert_eq!(compare(Size, true, big, b), Less);
    }
}

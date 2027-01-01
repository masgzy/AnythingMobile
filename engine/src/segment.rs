//! 分词层 —— Go `core/ftsanalyzer.go` 的 Rust 等价物。
//!
//! - [`shared_jieba`]：jieba 分词器单例，词典与 Go 版同源
//!   （`core/data/dict_zh_min.txt` gzip 内嵌，加载后分词口径一致）；
//! - [`CjkBigramTokenizer`]：big 字段用 —— 字符级 unigram+bigram；
//!   bigram 的 Position = 起始 rune 的 0-based 序号且随文本连续递增；
//! - [`JiebaTokenizer`]：words 字段用 —— ASCII 连续段按字母数字 runs
//!   自切（避免 jieba 对无空格英文的切分不确定性），其余（CJK/全角）段
//!   交给 jieba 切词（gse 同款两段式）。
//!
//! 小写化采用 [`crate::textutil::lower_simple`] 的相同规则（Go strings.ToLower
//! 同款单字符简单映射）；big 字段按字符惰性转换，索引与查询两端一致。

use std::io::BufReader;
use std::sync::OnceLock;

use jieba_rs::Jieba;
use tantivy::tokenizer::{BoxTokenStream, Token, TokenStream, Tokenizer};

/// 与 Go 版同源的极简中文词典（gzip 压缩，11 万词条 / 解压 1.5MB）。
static DICT_GZ: &[u8] = include_bytes!("../data/dict_zh_min.txt.gz");

static JIEBA: OnceLock<Jieba> = OnceLock::new();

/// jieba 分词器单例（索引与查询两端共享；词典加载一次性）。
/// 词典加载失败不致命：words 字段自动降级为空（big 字段语义不受影响）。
pub fn shared_jieba() -> Option<&'static Jieba> {
    if let Some(j) = JIEBA.get() {
        return Some(j);
    }
    let mut jieba = Jieba::empty();
    let gz = flate2::read::GzDecoder::new(DICT_GZ);
    let mut reader = BufReader::new(gz);
    if jieba.load_dict(&mut reader).is_err() {
        return None;
    }
    let _ = JIEBA.set(jieba);
    JIEBA.get()
}

// ---------------------------------------------------------------- big 字段

/// 字符级 unigram+bigram 分词器（Go `bigramTokenizer` 直译）。
#[derive(Debug, Clone, Default)]
pub struct CjkBigramTokenizer;

/// 仅保留两个已小写字符的窗口；不预生成小写全文、字符/offset 数组或 tokens。
/// 同一字符先发 unigram 再发 bigram，二者 position 均为起始 rune 的 0-based 序号。
/// offset 沿用旧实现的「小写后文本字节偏移」，并非原始输入偏移。
struct RuneGramTokenStream<'a> {
    chars: std::str::Chars<'a>,
    first: Option<char>,
    second: Option<char>,
    offset: usize,
    position: usize,
    emit_bigram: bool,
    token: Token,
}

impl<'a> RuneGramTokenStream<'a> {
    fn new(text: &'a str) -> Self {
        let mut chars = text.chars();
        let first = Self::next_lower(&mut chars);
        let second = Self::next_lower(&mut chars);
        Self {
            chars,
            first,
            second,
            offset: 0,
            position: 0,
            emit_bigram: false,
            // 两个 Unicode scalar 最多 8 字节，advance 不再逐 token 分配。
            token: Token {
                text: String::with_capacity(8),
                ..Token::default()
            },
        }
    }

    fn next_lower(chars: &mut std::str::Chars<'_>) -> Option<char> {
        // 与 lower_simple 完全相同：仅取第一个映射字符，不进行一对多展开。
        chars.next().map(|c| c.to_lowercase().next().unwrap_or(c))
    }
}

impl TokenStream for RuneGramTokenStream<'_> {
    fn advance(&mut self) -> bool {
        let Some(first) = self.first else {
            return false;
        };
        // 所有字段均重写；下游 token_mut 的改动不影响游标或下一 token。
        self.token.offset_from = self.offset;
        self.token.offset_to = self.offset + first.len_utf8();
        self.token.position = self.position;
        self.token.position_length = 1;
        self.token.text.clear();
        self.token.text.push(first);

        if self.emit_bigram {
            let second = self.second.expect("bigram requires a second character");
            self.token.offset_to += second.len_utf8();
            self.token.text.push(second);
            self.offset += first.len_utf8();
            self.position += 1;
            self.first = self.second;
            self.second = Self::next_lower(&mut self.chars);
            self.emit_bigram = false;
        } else if self.second.is_some() {
            self.emit_bigram = true;
        } else {
            self.first = None;
        }
        true
    }

    fn token(&self) -> &Token {
        &self.token
    }

    fn token_mut(&mut self) -> &mut Token {
        &mut self.token
    }
}

/// 消费 jieba 预生成的 token；移动所有权，不保留/克隆已发出的 token。
struct VecTokenStream {
    tokens: std::vec::IntoIter<Token>,
    cur: Token,
}

impl VecTokenStream {
    fn new(tokens: Vec<Token>) -> Self {
        VecTokenStream {
            tokens: tokens.into_iter(),
            cur: Token::default(),
        }
    }
}

impl TokenStream for VecTokenStream {
    fn advance(&mut self) -> bool {
        if let Some(token) = self.tokens.next() {
            self.cur = token;
            true
        } else {
            false
        }
    }

    fn token(&self) -> &Token {
        &self.cur
    }

    fn token_mut(&mut self) -> &mut Token {
        &mut self.cur
    }
}

impl Tokenizer for CjkBigramTokenizer {
    type TokenStream<'a> = BoxTokenStream<'a>;

    fn token_stream<'a>(&'a mut self, text: &'a str) -> Self::TokenStream<'a> {
        BoxTokenStream::new(RuneGramTokenStream::new(text))
    }
}

// ---------------------------------------------------------------- words 字段

/// jieba 分词器（Go `gseTokenizer` 直译）：ASCII 段自切 + CJK 段交 jieba。
#[derive(Debug, Clone, Default)]
pub struct JiebaTokenizer;

impl Tokenizer for JiebaTokenizer {
    type TokenStream<'a> = BoxTokenStream<'a>;

    fn token_stream<'a>(&'a mut self, text: &'a str) -> Self::TokenStream<'a> {
        let lower = crate::textutil::lower_simple(text);
        if lower.is_empty() {
            return BoxTokenStream::new(VecTokenStream::new(Vec::new()));
        }
        let tokens = jieba_tokens(&lower);
        BoxTokenStream::new(VecTokenStream::new(tokens))
    }
}

/// words 字段的 token 序列：ASCII 连续段按字母数字 runs 自切，
/// 其余字符（CJK/全角）段整段交给 jieba 切词（Go `gseTokenizer` 同款）。
/// Position 为 token 序号（0-based 连续递增，无短语查询依赖）。
fn jieba_tokens(lower: &str) -> Vec<Token> {
    let mut out: Vec<Token> = Vec::new();
    let mut pos = 0usize;
    let push = |text: String, offset_from: usize, out: &mut Vec<Token>, pos: &mut usize| {
        out.push(Token {
            offset_from,
            offset_to: offset_from + text.len(),
            position: *pos,
            text,
            position_length: 1,
        });
        *pos += 1;
    };

    let mut seg_start: Option<usize> = None; // 当前 ASCII 段起点（字节）
    let mut cjk_start: Option<usize> = None; // 当前非 ASCII 段起点（字节）

    macro_rules! flush_ascii {
        ($end:expr) => {{
            if let Some(s) = seg_start.take() {
                let seg = &lower[s..$end];
                let mut cur = String::new();
                let mut cur_start = 0usize;
                for (bi, c) in seg.char_indices() {
                    if c.is_ascii_lowercase() || c.is_ascii_digit() {
                        if cur.is_empty() {
                            cur_start = bi;
                        }
                        cur.push(c);
                    } else if !cur.is_empty() {
                        push(std::mem::take(&mut cur), s + cur_start, &mut out, &mut pos);
                    }
                }
                if !cur.is_empty() {
                    push(cur, s + cur_start, &mut out, &mut pos);
                }
            }
        }};
    }
    macro_rules! flush_cjk {
        ($end:expr) => {{
            if let Some(s) = cjk_start.take() {
                let seg = &lower[s..$end];
                if let Some(jieba) = shared_jieba() {
                    for w in jieba.cut(seg, false) {
                        let w = w.word.trim();
                        if w.is_empty() {
                            continue;
                        }
                        push(w.to_string(), s, &mut out, &mut pos);
                    }
                }
            }
        }};
    }

    for (bi, c) in lower.char_indices() {
        if c.is_ascii() {
            flush_cjk!(bi);
            if seg_start.is_none() {
                seg_start = Some(bi);
            }
        } else {
            flush_ascii!(bi);
            if cjk_start.is_none() {
                cjk_start = Some(bi);
            }
        }
    }
    flush_ascii!(lower.len());
    flush_cjk!(lower.len());
    out
}

// ---------------------------------------------------------------- 测试

#[cfg(test)]
mod tests {
    use super::*;

    fn terms_of(mut t: impl Tokenizer, text: &str) -> Vec<String> {
        // Tokenizer::token_stream 以 &mut self 调用，按值传入即可
        let mut stream = t.token_stream(text);
        let mut out = Vec::new();
        stream.process(&mut |tk| out.push(tk.text.clone()));
        out
    }

    fn assert_same_token(actual: &Token, expected: &Token) {
        assert_eq!(
            (
                actual.text.as_str(),
                actual.offset_from,
                actual.offset_to,
                actual.position,
                actual.position_length,
            ),
            (
                expected.text.as_str(),
                expected.offset_from,
                expected.offset_to,
                expected.position,
                expected.position_length,
            ),
        );
    }

    /// 旧实现的独立 oracle：小写全文 + chars + offset 表。
    /// 逐个交付预期 token，避免长正文测试再额外持有整个 Vec<Token>。
    fn visit_legacy_grams(text: &str, mut visit: impl FnMut(Token)) {
        let lower = crate::textutil::lower_simple(text);
        let chars: Vec<char> = lower.chars().collect();
        let mut starts: Vec<usize> = lower.char_indices().map(|(i, _)| i).collect();
        starts.push(lower.len());
        for i in 0..chars.len() {
            visit(Token {
                offset_from: starts[i],
                offset_to: starts[i + 1],
                position: i,
                text: chars[i].to_string(),
                position_length: 1,
            });
            if i + 2 <= chars.len() {
                visit(Token {
                    offset_from: starts[i],
                    offset_to: starts[i + 2],
                    position: i,
                    text: chars[i..i + 2].iter().collect(),
                    position_length: 1,
                });
            }
        }
    }

    fn assert_legacy_grams(text: &str) {
        let mut tokenizer = CjkBigramTokenizer;
        let mut stream = tokenizer.token_stream(text);
        visit_legacy_grams(text, |expected| {
            assert!(stream.advance(), "missing token: {expected:?}");
            assert_same_token(stream.token(), &expected);
        });
        assert!(!stream.advance(), "unexpected extra token");
        assert!(!stream.advance(), "exhaustion must be stable");
    }

    #[test]
    fn jieba_dict_loads_from_gz() {
        let j = shared_jieba().expect("词典应成功加载");
        // 词典内的词条必须能整词切出（与 Go gse 同源词典同口径）
        let words: Vec<&str> = j
            .cut("中华人民共和国", false)
            .iter()
            .map(|t| t.word)
            .collect();
        assert!(
            words.contains(&"中华人民共和国") || words.contains(&"中华"),
            "词典切词异常: {words:?}"
        );
    }

    #[test]
    fn bigram_tokenizer_unigram_and_bigram() {
        let t = CjkBigramTokenizer;
        assert_eq!(terms_of(t.clone(), "AB"), vec!["a", "ab", "b"]);
        assert_eq!(terms_of(t.clone(), "中文"), vec!["中", "中文", "文"]);
        // 空串无 token
        assert_eq!(terms_of(t.clone(), ""), Vec::<String>::new());
    }

    #[test]
    fn bigram_positions_continuous() {
        let mut t = CjkBigramTokenizer;
        let mut stream = t.token_stream("abc");
        let mut bigram_positions = Vec::new();
        stream.process(&mut |tk| {
            if tk.text.chars().count() == 2 {
                bigram_positions.push(tk.position);
            }
        });
        assert_eq!(bigram_positions, vec![0, 1], "bigram 位置连续无空洞");
    }

    #[test]
    fn bigram_stream_matches_legacy_unicode_and_metadata() {
        for text in [
            "",
            "A",
            "中",
            "𐐀",
            "AbC 123-中文.txt",
            "a\nB\r\n中\t文\u{2028}Z",
            // 简单映射不展开 İ，且映射后的 UTF-8 长度可缩短或增长。
            "İKȺẞＡΒΓΣΟΣ𐐀Z",
            "é中🦀A\u{0301}👩\u{200d}💻\0\u{10ffff}",
        ] {
            assert_legacy_grams(text);
        }

        // 明确锁定小写后偏移，而不是误用原文的 UTF-8 字节位置。
        let mut stream = RuneGramTokenStream::new("İȺ𐐀\nZ");
        let mut actual = Vec::new();
        while stream.advance() {
            let t = stream.token();
            actual.push((t.text.clone(), t.offset_from, t.offset_to, t.position));
        }
        let expected = [
            ("i", 0, 1, 0),
            ("iⱥ", 0, 4, 0),
            ("ⱥ", 1, 4, 1),
            ("ⱥ𐐨", 1, 8, 1),
            ("𐐨", 4, 8, 2),
            ("𐐨\n", 4, 9, 2),
            ("\n", 8, 9, 3),
            ("\nz", 8, 10, 3),
            ("z", 9, 10, 4),
        ];
        assert_eq!(
            actual,
            expected
                .into_iter()
                .map(|(s, from, to, pos)| (s.to_string(), from, to, pos))
                .collect::<Vec<_>>()
        );
    }

    #[test]
    fn bigram_stream_matches_legacy_many_unicode_boundaries() {
        let alphabet = [
            'A',
            'z',
            '\n',
            '\r',
            '\t',
            '\0',
            '中',
            'é',
            'İ',
            'K',
            'Ⱥ',
            'Σ',
            '\u{0301}',
            '\u{200d}',
            '🦀',
            '𐐀',
            '\u{10ffff}',
        ];
        for first in alphabet {
            for second in alphabet {
                let text: String = [first, second, 'B'].into_iter().collect();
                assert_legacy_grams(&text);
            }
        }
    }

    #[test]
    fn bigram_stream_matches_legacy_megabyte_body() {
        let paragraph = "Report2027 中文正文 İKȺΣ𐐀🦀\nNext LINE\r\n";
        let text = paragraph.repeat((1024 * 1024) / paragraph.len() + 1);
        assert!(text.len() >= 1024 * 1024);
        assert_legacy_grams(&text);
    }

    #[test]
    fn bigram_stream_is_lazy_and_reuses_text_capacity() {
        let text = "🦀𐐀AB中文\n".repeat(1024);
        let mut stream = RuneGramTokenStream::new(&text);
        // 构造只读两个 scalar；unigram 不前移窗口，bigram 后才再读一个。
        assert_eq!(stream.chars.as_str(), &text[8..]);
        let allocation = stream.token().text.as_ptr();
        let capacity = stream.token().text.capacity();
        assert!(stream.advance());
        assert_eq!(stream.chars.as_str(), &text[8..]);
        assert!(stream.advance());
        assert_eq!(stream.chars.as_str(), &text[9..]);
        while stream.advance() {
            assert_eq!(stream.token().text.as_ptr(), allocation);
            assert_eq!(stream.token().text.capacity(), capacity);
        }
    }

    #[test]
    fn bigram_token_mut_does_not_change_following_tokens() {
        let text = "İA🦀\n中Ⱥ";
        let mut tokenizer = CjkBigramTokenizer;
        let mut stream = tokenizer.token_stream(text);
        visit_legacy_grams(text, |expected| {
            assert!(stream.advance());
            assert_same_token(stream.token(), &expected);
            let current = stream.token_mut();
            current.text = "downstream replacement longer than two characters".to_string();
            current.offset_from = usize::MAX;
            current.offset_to = usize::MAX;
            current.position = usize::MAX;
            current.position_length = 99;
            assert_eq!(stream.token().position_length, 99);
        });
        assert!(!stream.advance());
        assert_eq!(stream.token().position_length, 99);
        drop(stream);
        // 同一 tokenizer 的新流从头开始，不泄漏旧 cursor/token_mut 状态。
        let mut stream = tokenizer.token_stream("AB");
        assert!(stream.advance());
        assert_eq!(stream.token().text, "a");
        assert_eq!(stream.token().position, 0);
        assert_eq!(stream.token().offset_from, 0);
    }

    #[test]
    fn jieba_tokenizer_ascii_runs_self_split() {
        let t = JiebaTokenizer;
        // 纯 ASCII：按字母数字 runs 切，非字母数字字符为分隔
        assert_eq!(
            terms_of(t.clone(), "abc-123.txt"),
            vec!["abc", "123", "txt"]
        );
    }

    #[test]
    fn jieba_tokenizer_cjk_via_dict() {
        let t = JiebaTokenizer;
        let terms = terms_of(t.clone(), "中文文本");
        assert!(!terms.is_empty());
        assert!(
            terms.iter().any(|w| w.chars().count() >= 2),
            "CJK 段应交 jieba 切出词条: {terms:?}"
        );
    }

    #[test]
    fn jieba_tokenizer_mixed() {
        // Go gseTokenizer 同语义：ASCII 段按字母数字 runs 自切，
        // "2024final" 为一个连续 run（字母数字之间无分隔不切断）
        let t = JiebaTokenizer;
        let terms = terms_of(t.clone(), "报告2024final.docx");
        assert!(terms.contains(&"2024final".to_string()), "实际: {terms:?}");
        assert!(terms.contains(&"docx".to_string()), "实际: {terms:?}");
        assert!(
            !terms.contains(&"final".to_string()),
            "run 不中途切断: {terms:?}"
        );
        assert!(
            !terms.contains(&"2024".to_string()),
            "run 不中途切断: {terms:?}"
        );
    }

    #[test]
    fn jieba_stream_preserves_generated_tokens_and_metadata() {
        for text in [
            "",
            "AbC-123.TXT\nReport2027",
            "中华人民共和国 中文文本\n报告2024Final.DOCX",
            "İKȺΣＡＢＣ🦀\r\nMiXeD中文",
        ] {
            let expected = jieba_tokens(&crate::textutil::lower_simple(text));
            let mut tokenizer = JiebaTokenizer;
            let mut stream = tokenizer.token_stream(text);
            for token in expected {
                assert!(stream.advance());
                assert_same_token(stream.token(), &token);
                // 在下个 advance 之前允许过滤器修改当前 token 的全部内容。
                *stream.token_mut() = Token::default();
            }
            assert!(!stream.advance());
            assert!(!stream.advance());
        }
    }

    #[test]
    fn vec_token_stream_moves_text_instead_of_cloning() {
        let tokens = jieba_tokens("a-long-ascii-token another-token");
        let allocations: Vec<_> = tokens.iter().map(|t| t.text.as_ptr()).collect();
        let mut stream = VecTokenStream::new(tokens);
        for allocation in allocations {
            assert!(stream.advance());
            assert_eq!(stream.token().text.as_ptr(), allocation);
        }
        assert!(!stream.advance());
    }
}

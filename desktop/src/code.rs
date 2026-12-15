pub fn one_time_code(text: &str) -> Option<String> {
    let lower = text.to_lowercase();
    let words: Vec<&str> = lower
        .split(|c: char| !c.is_alphanumeric())
        .filter(|w| !w.is_empty())
        .collect();
    let has_keyword = words.iter().any(|w| {
        matches!(*w, "code" | "codes" | "otp" | "passcode" | "pin" | "2fa" | "mfa")
            || w.starts_with("verif")
    }) || words.windows(2).any(|w| w[0] == "one" && w[1] == "time");
    if !has_keyword {
        return None;
    }

    let bytes = text.as_bytes();
    let mut groups: Vec<(usize, usize)> = Vec::new();
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i].is_ascii_digit() {
            let start = i;
            while i < bytes.len() && bytes[i].is_ascii_digit() {
                i += 1;
            }
            groups.push((start, i));
        } else {
            i += 1;
        }
    }

    let mut candidates: Vec<(usize, usize, String)> = Vec::new();
    let mut g = 0;
    while g < groups.len() {
        let mut chain_end = g + 1;
        while chain_end < groups.len() {
            let between = &text[groups[chain_end - 1].1..groups[chain_end].0];
            if between == " " || between == "-" {
                chain_end += 1;
            } else {
                break;
            }
        }
        if chain_end - g >= 2 {
            let parts = &groups[g..chain_end];
            let all_sizes = parts.iter().all(|&(s, e)| (3..=4).contains(&(e - s)));
            let total: usize = parts.iter().map(|&(s, e)| e - s).sum();
            if all_sizes && (6..=8).contains(&total) {
                let digits: String = parts
                    .iter()
                    .map(|&(s, e)| &text[s..e])
                    .collect::<Vec<_>>()
                    .concat();
                candidates.push((parts[0].0, parts[parts.len() - 1].1, digits));
            } else {
                for &(s, e) in parts {
                    candidates.push((s, e, text[s..e].to_string()));
                }
            }
        } else {
            let (s, e) = groups[g];
            candidates.push((s, e, text[s..e].to_string()));
        }
        g = chain_end;
    }

    for (start, end, digits) in candidates {
        if !(4..=8).contains(&digits.len()) {
            continue;
        }
        let before = text[..start].chars().next_back();
        if before.is_some_and(|c| c.is_alphanumeric() || matches!(c, '$' | '£' | '€' | '#' | '+')) {
            continue;
        }
        let mut after = text[end..].chars();
        if let Some(c) = after.next() {
            if c.is_alphanumeric() {
                continue;
            }
            if matches!(c, '.' | ',' | ':' | '/') && after.next().is_some_and(|d| d.is_ascii_digit()) {
                continue;
            }
        }
        return Some(digits);
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn verification_code() {
        assert_eq!(one_time_code("Your Acme verification code is 482913"), Some("482913".into()));
    }

    #[test]
    fn pin_with_period() {
        assert_eq!(one_time_code("Use 7316 to sign in. It is your PIN"), Some("7316".into()));
    }

    #[test]
    fn split_passcode() {
        assert_eq!(one_time_code("Your one time passcode: 381 204"), Some("381204".into()));
    }

    #[test]
    fn prefixed_code() {
        assert_eq!(one_time_code("G-559102 is your code"), Some("559102".into()));
    }

    #[test]
    fn no_keyword() {
        assert_eq!(one_time_code("Order 123456 has shipped"), None);
    }

    #[test]
    fn too_short() {
        assert_eq!(one_time_code("Your code expires in 10 minutes"), None);
    }

    #[test]
    fn time_of_day() {
        assert_eq!(one_time_code("Code for the 12:30 meeting"), None);
    }

    #[test]
    fn currency_prefix() {
        assert_eq!(one_time_code("Promo code saves £1500 today"), None);
    }

    #[test]
    fn too_long() {
        assert_eq!(one_time_code("Your code 1234567890123 arrived"), None);
    }

    #[test]
    fn shopping_has_no_keyword() {
        assert_eq!(one_time_code("Shopping list: 4 items, 2026 total"), None);
    }

    #[test]
    fn hash_prefix() {
        assert_eq!(one_time_code("Code #48291 was used"), None);
    }

    #[test]
    fn hyphenated_pair() {
        assert_eq!(one_time_code("Your code is 1234-5678"), Some("12345678".into()));
    }
}

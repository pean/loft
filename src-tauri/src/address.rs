//! Address headers: "Anna Lind" <anna@x.se>, bo@y.se

/// Splits a list on commas (and `extra` separators) outside quotes and
/// angle brackets. Typed lists also use `;`; received headers don't.
pub fn split(list: &str, extra: &[char]) -> Vec<String> {
    let (mut out, mut cur) = (Vec::new(), String::new());
    let (mut quoted, mut angle) = (false, false);
    for c in list.chars() {
        match c {
            '"' => quoted = !quoted,
            '<' => angle = true,
            '>' => angle = false,
            c if (c == ',' || extra.contains(&c)) && !quoted && !angle => {
                out.push(std::mem::take(&mut cur));
                continue;
            }
            _ => {}
        }
        cur.push(c);
    }
    out.push(cur);
    out.into_iter()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .collect()
}

/// One address as `(name, address)`; the name is empty for a bare address.
pub fn parts(a: &str) -> (&str, &str) {
    match (a.rfind('<'), a.rfind('>')) {
        (Some(s), Some(e)) if s < e => (a[..s].trim().trim_matches('"').trim(), a[s + 1..e].trim()),
        _ => ("", a.trim()),
    }
}

/// `"Anna Lind" <Anna@x.se>` → `anna@x.se`.
pub fn email(a: &str) -> String {
    parts(a).1.to_ascii_lowercase()
}

/// The bare addresses in a typed list, lowercased.
pub fn emails(list: &str) -> Vec<String> {
    split(list, &[';']).iter().map(|a| email(a)).collect()
}

/// `"Anna Lind" <anna@x.se>` → `Anna Lind`; a bare address stays as is.
pub fn display_name(from: &str) -> String {
    let from = from.trim();
    if let Some((name, _)) = from.split_once('<') {
        let name = name.trim().trim_matches('"').trim();
        if !name.is_empty() {
            return name.to_string();
        }
    }
    from.trim_matches(|c| c == '<' || c == '>').to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_addresses() {
        assert_eq!(
            emails("\"Ek, Bo\" <Bo@X.se>; anna@x.se"),
            ["bo@x.se", "anna@x.se"]
        );
        assert_eq!(email("\"Anna Lind\" <Anna@x.se>"), "anna@x.se");
        assert_eq!(email(" Anna@x.se "), "anna@x.se");
    }

    #[test]
    fn splits_outside_quotes_and_brackets() {
        assert_eq!(split("a@x.se; b@x.se", &[]), ["a@x.se; b@x.se"]);
        assert_eq!(split("a@x.se; b@x.se", &[';']), ["a@x.se", "b@x.se"]);
        assert_eq!(
            split("\"Ek, Bo\" <bo@x.se>, <c@x.se>", &[';']),
            ["\"Ek, Bo\" <bo@x.se>", "<c@x.se>"]
        );
    }

    #[test]
    fn display_names() {
        assert_eq!(display_name("\"Anna Lind\" <anna@x.se>"), "Anna Lind");
        assert_eq!(display_name("Bo Ek <bo@x.se>"), "Bo Ek");
        assert_eq!(display_name("<bo@x.se>"), "bo@x.se");
        assert_eq!(display_name("bo@x.se"), "bo@x.se");
    }
}

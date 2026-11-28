//! The editable document plus undo/redo. The document is kept as a JSON tree
//! (Discohook `d2` QueryData) so that unknown/new Discord fields survive a
//! round-trip, and every edit is addressed with a JSON Pointer (RFC 6901).

use crate::error::{CoreError, Result};
use crate::util::assign_keys;
use serde_json::{Map, Value};
use std::time::{Duration, Instant};

const MAX_UNDO: usize = 150;
const COALESCE_WINDOW: Duration = Duration::from_millis(900);

pub struct Editor {
    pub doc: Value,
    undo: Vec<Value>,
    redo: Vec<Value>,
    /// Path of the last text edit; consecutive keystrokes on the same field
    /// collapse into a single undo step.
    last_text_edit: Option<(String, Instant)>,
    pub revision: u64,
}

pub fn parse_pointer(path: &str) -> Result<Vec<String>> {
    if path.is_empty() {
        return Ok(vec![]);
    }
    if !path.starts_with('/') {
        return Err(CoreError::Invalid(format!("Chemin invalide : {path}")));
    }
    Ok(path[1..]
        .split('/')
        .map(|t| t.replace("~1", "/").replace("~0", "~"))
        .collect())
}

fn index_of(token: &str, len: usize, allow_end: bool) -> Result<usize> {
    let i: usize = token
        .parse()
        .map_err(|_| CoreError::Invalid(format!("Index invalide : {token}")))?;
    if i < len || (allow_end && i == len) {
        Ok(i)
    } else {
        Err(CoreError::Invalid(format!("Index hors limites : {i}")))
    }
}

/// Walks to `tokens`, creating missing intermediate objects.
pub(crate) fn walk_create<'a>(mut cur: &'a mut Value, tokens: &[String]) -> Result<&'a mut Value> {
    for t in tokens {
        cur = match cur {
            Value::Object(map) => map.entry(t.clone()).or_insert_with(|| Value::Object(Map::new())),
            Value::Array(items) => {
                let i = index_of(t, items.len(), false)?;
                &mut items[i]
            }
            other => {
                // Replace scalars/null on the way with an object (e.g. `footer: null`).
                *other = Value::Object(Map::new());
                match other {
                    Value::Object(map) => map.entry(t.clone()).or_insert_with(|| Value::Object(Map::new())),
                    _ => unreachable!(),
                }
            }
        };
    }
    Ok(cur)
}

fn walk<'a>(mut cur: &'a mut Value, tokens: &[String]) -> Result<&'a mut Value> {
    for t in tokens {
        cur = match cur {
            Value::Object(map) => map
                .get_mut(t)
                .ok_or_else(|| CoreError::Invalid(format!("Clé introuvable : {t}")))?,
            Value::Array(items) => {
                let i = index_of(t, items.len(), false)?;
                &mut items[i]
            }
            _ => return Err(CoreError::Invalid(format!("Chemin invalide à « {t} »"))),
        };
    }
    Ok(cur)
}

impl Editor {
    pub fn new(doc: Value) -> Self {
        Editor { doc, undo: vec![], redo: vec![], last_text_edit: None, revision: 1 }
    }

    pub fn can_undo(&self) -> bool {
        !self.undo.is_empty()
    }
    pub fn can_redo(&self) -> bool {
        !self.redo.is_empty()
    }

    fn checkpoint(&mut self, text_path: Option<&str>) {
        if let (Some(path), Some((last, at))) = (text_path, &self.last_text_edit) {
            if last == path && at.elapsed() < COALESCE_WINDOW {
                self.last_text_edit = Some((path.to_string(), Instant::now()));
                self.redo.clear();
                return;
            }
        }
        self.last_text_edit = text_path.map(|p| (p.to_string(), Instant::now()));
        self.undo.push(self.doc.clone());
        if self.undo.len() > MAX_UNDO {
            self.undo.remove(0);
        }
        self.redo.clear();
    }

    fn bump(&mut self) {
        self.revision += 1;
    }

    /// Runs a mutation on a scratch copy; the document and history are only
    /// touched if it succeeds.
    fn mutate(&mut self, text_path: Option<&str>, f: impl FnOnce(&mut Value) -> Result<()>) -> Result<()> {
        let mut next = self.doc.clone();
        f(&mut next)?;
        assign_keys(&mut next, false);
        if next == self.doc {
            return Ok(());
        }
        self.checkpoint(text_path);
        self.doc = next;
        self.bump();
        Ok(())
    }

    pub fn set(&mut self, path: &str, value: Value) -> Result<()> {
        let tokens = parse_pointer(path)?;
        let is_text = value.is_string();
        self.mutate(is_text.then_some(path), |doc| {
            let Some((last, parent)) = tokens.split_last() else {
                *doc = value;
                return Ok(());
            };
            let target = walk_create(doc, parent)?;
            match target {
                Value::Object(map) => {
                    map.insert(last.clone(), value);
                }
                Value::Array(items) => {
                    let i = index_of(last, items.len(), false)?;
                    items[i] = value;
                }
                _ => return Err(CoreError::Invalid(format!("Impossible d'écrire {path}"))),
            }
            Ok(())
        })
    }

    /// Sets a string; an empty string removes the key instead (Discord
    /// generally rejects empty strings) and prunes objects left empty.
    pub fn set_text(&mut self, path: &str, text: String) -> Result<()> {
        if text.is_empty() {
            let tokens = parse_pointer(path)?;
            self.mutate(Some(path), |doc| {
                remove_and_prune(doc, &tokens);
                Ok(())
            })
        } else {
            self.set(path, Value::String(text))
        }
    }

    pub fn remove(&mut self, path: &str) -> Result<()> {
        let tokens = parse_pointer(path)?;
        if tokens.is_empty() {
            return Err(CoreError::Invalid("Impossible de supprimer la racine".into()));
        }
        self.mutate(None, |doc| {
            let (last, parent) = tokens.split_last().unwrap();
            match walk(doc, parent)? {
                Value::Object(map) => {
                    map.shift_remove(last);
                }
                Value::Array(items) => {
                    let i = index_of(last, items.len(), false)?;
                    items.remove(i);
                }
                _ => return Err(CoreError::Invalid(format!("Impossible de supprimer {path}"))),
            }
            Ok(())
        })
    }

    /// Inserts into the array at `array_path` (created if missing). A
    /// negative index appends.
    pub fn insert(&mut self, array_path: &str, index: i64, value: Value) -> Result<()> {
        let tokens = parse_pointer(array_path)?;
        self.mutate(None, |doc| {
            let target = walk_create(doc, &tokens)?;
            if !target.is_array() {
                if target.as_object().map(Map::is_empty).unwrap_or(true) {
                    *target = Value::Array(vec![]);
                } else {
                    return Err(CoreError::Invalid(format!("{array_path} n'est pas une liste")));
                }
            }
            let items = target.as_array_mut().unwrap();
            let i = if index < 0 { items.len() } else { (index as usize).min(items.len()) };
            items.insert(i, value);
            Ok(())
        })
    }

    pub fn move_item(&mut self, array_path: &str, from: usize, to: usize) -> Result<()> {
        let tokens = parse_pointer(array_path)?;
        self.mutate(None, |doc| {
            let items = walk(doc, &tokens)?
                .as_array_mut()
                .ok_or_else(|| CoreError::Invalid(format!("{array_path} n'est pas une liste")))?;
            if from >= items.len() || to >= items.len() {
                return Err(CoreError::Invalid("Déplacement hors limites".into()));
            }
            let item = items.remove(from);
            items.insert(to, item);
            Ok(())
        })
    }

    /// Duplicates the array element at `item_path` right after itself, with
    /// fresh editor keys.
    pub fn duplicate(&mut self, item_path: &str) -> Result<()> {
        let tokens = parse_pointer(item_path)?;
        let (last, parent) = tokens
            .split_last()
            .ok_or_else(|| CoreError::Invalid("Chemin vide".into()))?;
        self.mutate(None, |doc| {
            let items = walk(doc, parent)?
                .as_array_mut()
                .ok_or_else(|| CoreError::Invalid(format!("{item_path} n'est pas un élément de liste")))?;
            let i = index_of(last, items.len(), false)?;
            let mut copy = items[i].clone();
            regenerate_keys(&mut copy);
            items.insert(i + 1, copy);
            Ok(())
        })
    }

    /// Moves the array element at `from_path` into the array at `to_array`
    /// (created if missing) at `index` (negative = append), in one undo
    /// step. Paths are resolved before the removal, so `to_array` may be a
    /// sibling that comes after the moved element.
    pub fn relocate(&mut self, from_path: &str, to_array: &str, index: i64) -> Result<()> {
        let from = parse_pointer(from_path)?;
        let mut to = parse_pointer(to_array)?;
        let (last, parent) = from.split_last().ok_or_else(|| CoreError::Invalid("Chemin vide".into()))?;
        if to.starts_with(&from) {
            return Err(CoreError::Invalid("Impossible de déplacer un élément dans lui-même".into()));
        }
        // Removing from `parent` shifts later siblings: fix up `to` if it
        // goes through one of them.
        let from_index: usize = last.parse().map_err(|_| CoreError::Invalid("Index invalide".into()))?;
        if to.len() > parent.len() && to[..parent.len()] == *parent {
            if let Ok(i) = to[parent.len()].parse::<usize>() {
                if i > from_index {
                    to[parent.len()] = (i - 1).to_string();
                }
            }
        }
        self.mutate(None, |doc| {
            let items = walk(doc, parent)?
                .as_array_mut()
                .ok_or_else(|| CoreError::Invalid("Source invalide".into()))?;
            let i = index_of(last, items.len(), false)?;
            let item = items.remove(i);
            let target = walk_create(doc, &to)?;
            if !target.is_array() {
                *target = Value::Array(vec![]);
            }
            let arr = target.as_array_mut().unwrap();
            let at = if index < 0 { arr.len() } else { (index as usize).min(arr.len()) };
            arr.insert(at, item);
            Ok(())
        })
    }

    /// Reorders the array at `array_path` to follow `keys` (`_key`/`_id` of
    /// its elements) — the result of a drag & drop, as one undo step.
    /// Elements not listed keep their relative order at the end.
    pub fn reorder(&mut self, array_path: &str, keys: &[String]) -> Result<()> {
        let tokens = parse_pointer(array_path)?;
        self.mutate(None, |doc| {
            let items = walk(doc, &tokens)?
                .as_array_mut()
                .ok_or_else(|| CoreError::Invalid(format!("{array_path} n'est pas une liste")))?;
            let key_of = |v: &Value| v.get("_key").or_else(|| v.get("_id")).and_then(Value::as_str).map(String::from);
            let mut rest: Vec<Value> = std::mem::take(items);
            let mut ordered = Vec::with_capacity(rest.len());
            for k in keys {
                if let Some(pos) = rest.iter().position(|v| key_of(v).as_deref() == Some(k.as_str())) {
                    ordered.push(rest.remove(pos));
                }
            }
            ordered.extend(rest);
            *items = ordered;
            Ok(())
        })
    }

    /// Applies an arbitrary transformation as a single undo step.
    pub fn transform(&mut self, f: impl FnOnce(&mut Value) -> Result<()>) -> Result<()> {
        self.mutate(None, f)
    }

    /// Like [`transform`](Self::transform) for typing: consecutive edits with
    /// the same `key` make a single undo step, like [`set_text`](Self::set_text).
    pub fn transform_typing(&mut self, key: &str, f: impl FnOnce(&mut Value) -> Result<()>) -> Result<()> {
        self.mutate(Some(key), f)
    }

    /// Replaces the whole document (import, backup load…), undoable.
    pub fn replace(&mut self, mut doc: Value) {
        assign_keys(&mut doc, false);
        self.checkpoint(None);
        self.doc = doc;
        self.bump();
    }

    pub fn undo(&mut self) -> bool {
        match self.undo.pop() {
            Some(prev) => {
                self.redo.push(std::mem::replace(&mut self.doc, prev));
                self.last_text_edit = None;
                self.bump();
                true
            }
            None => false,
        }
    }

    pub fn redo(&mut self) -> bool {
        match self.redo.pop() {
            Some(next) => {
                self.undo.push(std::mem::replace(&mut self.doc, next));
                self.last_text_edit = None;
                self.bump();
                true
            }
            None => false,
        }
    }
}

/// Gives every keyed object inside `v` (and `v` itself) a fresh key.
fn regenerate_keys(v: &mut Value) {
    if let Value::Object(map) = v {
        for k in ["_key", "_id"] {
            if map.contains_key(k) {
                map.insert(k.into(), Value::String(crate::util::random_key(10)));
            }
        }
        for child in map.values_mut() {
            regenerate_keys(child);
        }
    } else if let Value::Array(items) = v {
        items.iter_mut().for_each(regenerate_keys);
    }
}

/// Removes the key at `tokens`, then removes now-empty parent objects that
/// live under object keys deeper than `/messages/N/data/<x>`.
fn remove_and_prune(doc: &mut Value, tokens: &[String]) {
    let Some((last, parent)) = tokens.split_last() else { return };
    let Ok(target) = walk(doc, parent) else { return };
    match target {
        Value::Object(map) => {
            map.shift_remove(last);
            if map.is_empty() && parent.len() >= 4 {
                // only prune objects held by an object key, never array elements
                let grandparent = &parent[..parent.len() - 1];
                if let Ok(Value::Object(_)) = walk(doc, grandparent) {
                    remove_and_prune(doc, parent);
                }
            }
        }
        Value::Array(items) => {
            if let Ok(i) = index_of(last, items.len(), false) {
                items.remove(i);
            }
        }
        _ => {}
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn ed() -> Editor {
        let mut doc = json!({"messages":[{"data":{"content":"hi"}}]});
        assign_keys(&mut doc, false);
        Editor::new(doc)
    }

    #[test]
    fn set_creates_intermediate_objects_and_undo_works() {
        let mut e = ed();
        e.insert("/messages/0/data/embeds", -1, json!({})).unwrap();
        e.set_text("/messages/0/data/embeds/0/footer/text", "foot".into()).unwrap();
        assert_eq!(e.doc["messages"][0]["data"]["embeds"][0]["footer"]["text"], "foot");
        e.remove("/messages/0/data/embeds/0/footer").unwrap();
        assert!(e.doc["messages"][0]["data"]["embeds"][0].get("footer").is_none());
        assert!(e.undo());
        assert_eq!(e.doc["messages"][0]["data"]["embeds"][0]["footer"]["text"], "foot");
        assert!(e.redo());
        assert!(e.doc["messages"][0]["data"]["embeds"][0].get("footer").is_none());
        // emptying a text field prunes the now-empty parent object
        e.set_text("/messages/0/data/embeds/0/author/name", "A".into()).unwrap();
        e.set_text("/messages/0/data/embeds/0/author/name", "".into()).unwrap();
        assert!(e.doc["messages"][0]["data"]["embeds"][0].get("author").is_none());
        assert!(e.doc["messages"][0]["data"]["embeds"][0].is_object());
    }

    #[test]
    fn keystrokes_coalesce() {
        let mut e = ed();
        e.set_text("/messages/0/data/content", "a".into()).unwrap();
        e.set_text("/messages/0/data/content", "ab".into()).unwrap();
        e.set_text("/messages/0/data/content", "abc".into()).unwrap();
        assert!(e.undo());
        assert_eq!(e.doc["messages"][0]["data"]["content"], "hi");
    }

    #[test]
    fn move_duplicate_remove() {
        let mut e = ed();
        e.insert("/messages/0/data/embeds", -1, json!({"title":"A"})).unwrap();
        e.insert("/messages/0/data/embeds", -1, json!({"title":"B"})).unwrap();
        e.move_item("/messages/0/data/embeds", 1, 0).unwrap();
        assert_eq!(e.doc["messages"][0]["data"]["embeds"][0]["title"], "B");
        e.duplicate("/messages/0/data/embeds/0").unwrap();
        let em = &e.doc["messages"][0]["data"]["embeds"];
        assert_eq!(em.as_array().unwrap().len(), 3);
        assert_ne!(em[0]["_key"], em[1]["_key"]);
        e.remove("/messages/0/data/embeds/0").unwrap();
        assert_eq!(e.doc["messages"][0]["data"]["embeds"].as_array().unwrap().len(), 2);
        assert!(e.set("/messages/9/data", json!({})).is_err());
    }

    #[test]
    fn reorder_by_keys() {
        let mut e = ed();
        e.set("/messages/0/data/embeds", json!([{"_key":"a"},{"_key":"b"},{"_key":"c"}])).unwrap();
        e.reorder("/messages/0/data/embeds", &["c".into(), "a".into()]).unwrap();
        let keys: Vec<_> = e.doc["messages"][0]["data"]["embeds"].as_array().unwrap().iter().map(|v| v["_key"].as_str().unwrap().to_string()).collect();
        assert_eq!(keys, ["c", "a", "b"]);
        assert!(e.undo());
        assert_eq!(e.doc["messages"][0]["data"]["embeds"][0]["_key"], "a");
    }

    #[test]
    fn relocate_into_later_sibling_and_out() {
        let mut e = ed();
        e.set("/messages/0/data/components", json!([
            {"type":10,"content":"a"},
            {"type":17,"components":[{"type":10,"content":"inside"}]}
        ])).unwrap();
        // move the text into the container that follows it
        e.relocate("/messages/0/data/components/0", "/messages/0/data/components/1/components", -1).unwrap();
        let c = &e.doc["messages"][0]["data"]["components"];
        assert_eq!(c.as_array().unwrap().len(), 1);
        assert_eq!(c[0]["components"][1]["content"], "a");
        // and back out, after the container
        e.relocate("/messages/0/data/components/0/components/1", "/messages/0/data/components", 1).unwrap();
        let c = &e.doc["messages"][0]["data"]["components"];
        assert_eq!(c[1]["content"], "a");
        assert!(e.relocate("/messages/0/data/components/0", "/messages/0/data/components/0/components", 0).is_err());
        assert!(e.undo());
        assert_eq!(e.doc["messages"][0]["data"]["components"].as_array().unwrap().len(), 1);
    }
}

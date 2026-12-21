use serde::{Deserialize, Serialize};
use std::fs;
use std::io::Read;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

const ANDROID_ROOT: &str = "/storage/emulated/0";
const TRASH_DIR_NAME: &str = ".zomo_trash";
const TRASH_INDEX_NAME: &str = "index.json";
const MAX_SCAN_DEPTH: usize = 5;
const MAX_SCAN_DIRS: usize = 800;
const MAX_BREAKDOWN_DEPTH: usize = 12;
const MAX_BREAKDOWN_DIRS: usize = 20_000;
const MAX_CATEGORY_RESULTS: usize = 120;
const MAX_SEARCH_RESULTS: usize = 150;
const MAX_PREVIEW_BYTES: usize = 64 * 1024;

#[derive(Serialize)]
pub struct StorageInfo {
    pub root: String,
    pub total_bytes: u64,
    pub used_bytes: u64,
    pub free_bytes: u64,
    pub used_percent: f64,
    pub has_permission: bool,
}

#[derive(Serialize, Clone)]
pub struct FileEntry {
    pub name: String,
    pub path: String,
    pub is_dir: bool,
    pub size: u64,
    pub ext: String,
    pub item_count: Option<usize>,
    pub modified: u64,
}

fn storage_root() -> String {
    if cfg!(target_os = "android") || Path::new(ANDROID_ROOT).exists() {
        ANDROID_ROOT.to_string()
    } else {
        std::env::var("HOME")
            .or_else(|_| std::env::var("USERPROFILE"))
            .unwrap_or_else(|_| ".".to_string())
    }
}

fn modified_secs(meta: &fs::Metadata) -> u64 {
    meta.modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

fn ext_lower(path: &Path) -> String {
    path.extension()
        .and_then(|e| e.to_str())
        .map(|s| s.to_ascii_lowercase())
        .unwrap_or_default()
}

fn count_visible_children(path: &Path) -> usize {
    match fs::read_dir(path) {
        Ok(rd) => rd
            .filter_map(|e| e.ok())
            .filter(|e| {
                e.file_name()
                    .to_str()
                    .map(|n| !n.starts_with('.'))
                    .unwrap_or(false)
            })
            .take(999)
            .count(),
        Err(_) => 0,
    }
}

fn should_skip_dir(path: &Path) -> bool {
    let name = match path.file_name().and_then(|n| n.to_str()) {
        Some(n) => n,
        None => return false,
    };
    if name.starts_with('.') {
        return true;
    }
    let s = path.to_string_lossy();
    s.contains("/Android/data") || s.contains("/Android/obb")
}

#[cfg(unix)]
fn stat_fs_bytes(path: &str) -> (u64, u64) {
    use std::ffi::CString;
    let c_path = match CString::new(path) {
        Ok(p) => p,
        Err(_) => return (0, 0),
    };
    unsafe {
        let mut stat: libc::statvfs = std::mem::zeroed();
        if libc::statvfs(c_path.as_ptr(), &mut stat) == 0 {
            let block = stat.f_frsize as u64;
            let total = (stat.f_blocks as u64).saturating_mul(block);
            let free = (stat.f_bavail as u64).saturating_mul(block);
            (total, free)
        } else {
            (0, 0)
        }
    }
}

#[cfg(not(unix))]
fn stat_fs_bytes(_path: &str) -> (u64, u64) {
    (0, 0)
}

#[tauri::command]
fn get_storage_info() -> StorageInfo {
    let root = storage_root();
    let has_permission = fs::read_dir(&root).is_ok();
    let (total_bytes, free_bytes) = stat_fs_bytes(&root);
    let used_bytes = total_bytes.saturating_sub(free_bytes);
    let used_percent = if total_bytes > 0 {
        (used_bytes as f64 / total_bytes as f64) * 100.0
    } else {
        0.0
    };
    StorageInfo {
        root,
        total_bytes,
        used_bytes,
        free_bytes,
        used_percent,
        has_permission,
    }
}

#[tauri::command]
fn list_dir(path: String, show_hidden: Option<bool>) -> Result<Vec<FileEntry>, String> {
    let show_h = show_hidden.unwrap_or(false);
    let rd = fs::read_dir(&path).map_err(|e| format!("Cannot open directory: {e}"))?;
    let mut entries = Vec::new();

    for item in rd.flatten() {
        let file_name = item.file_name().to_string_lossy().to_string();
        if !show_h && file_name.starts_with('.') {
            continue;
        }
        if file_name == TRASH_DIR_NAME {
            continue;
        }
        let item_path = item.path();
        let meta = match item.metadata() {
            Ok(m) => m,
            Err(_) => continue,
        };
        let is_dir = meta.is_dir();
        let entry = FileEntry {
            name: file_name,
            path: item_path.to_string_lossy().to_string(),
            is_dir,
            size: if is_dir { 0 } else { meta.len() },
            ext: if is_dir {
                String::new()
            } else {
                ext_lower(&item_path)
            },
            item_count: if is_dir {
                Some(count_visible_children(&item_path))
            } else {
                None
            },
            modified: modified_secs(&meta),
        };
        entries.push(entry);
    }

    entries.sort_by(|a, b| match (a.is_dir, b.is_dir) {
        (true, false) => std::cmp::Ordering::Less,
        (false, true) => std::cmp::Ordering::Greater,
        _ => a.name.to_lowercase().cmp(&b.name.to_lowercase()),
    });

    Ok(entries)
}

fn matches_category(ext: &str, category: &str) -> bool {
    match category {
        "picture" => matches!(
            ext,
            "jpg" | "jpeg" | "png" | "webp" | "gif" | "bmp" | "heic" | "heif" | "svg"
        ),
        "video" => matches!(ext, "mp4" | "mkv" | "mov" | "avi" | "webm" | "3gp" | "m4v"),
        "audio" => matches!(
            ext,
            "mp3" | "wav" | "ogg" | "m4a" | "flac" | "aac" | "opus" | "wma" | "amr"
        ),
        "archives" => matches!(ext, "zip" | "rar" | "7z" | "tar" | "gz" | "bz2" | "xz"),
        "apps" => matches!(ext, "apk" | "apks" | "xapk"),
        "docs" => matches!(
            ext,
            "pdf" | "doc" | "docx" | "txt" | "md" | "log" | "xls" | "xlsx" | "ppt" | "pptx" | "csv" | "json" | "xml" | "rtf"
        ),
        "downloads" => true,
        "recents" => !ext.is_empty(),
        _ => false,
    }
}

fn category_start_dirs(root: &str, category: &str) -> Vec<PathBuf> {
    let base = PathBuf::from(root);
    let candidates: &[&str] = match category {
        "picture" => &["DCIM", "Pictures", "Download", "Downloads"],
        "video" => &["DCIM", "Movies", "Download", "Downloads"],
        "audio" => &["Music", "Recordings", "Download", "Downloads", "Podcasts", "Notifications"],
        "archives" => &["Download", "Downloads", "Documents"],
        "apps" => &["Download", "Downloads", "Documents"],
        "docs" => &["Documents", "Download", "Downloads"],
        "downloads" => &["Download", "Downloads"],
        _ => &[],
    };
    let mut dirs: Vec<PathBuf> = candidates
        .iter()
        .map(|sub| base.join(sub))
        .filter(|p| p.is_dir())
        .collect();
    if dirs.is_empty() {
        dirs.push(base);
    }
    dirs
}

#[tauri::command]
fn scan_category(category: String) -> Vec<FileEntry> {
    let root = storage_root();
    let cat = category.to_ascii_lowercase();
    let start_dirs = category_start_dirs(&root, &cat);
    let mut stack: Vec<(PathBuf, usize)> = start_dirs.into_iter().map(|p| (p, 0)).collect();
    let mut visited_dirs = 0usize;
    let mut results = Vec::new();

    while let Some((dir, depth)) = stack.pop() {
        if visited_dirs >= MAX_SCAN_DIRS || (cat != "recents" && results.len() >= MAX_CATEGORY_RESULTS)
        {
            break;
        }
        visited_dirs += 1;

        let rd = match fs::read_dir(&dir) {
            Ok(r) => r,
            Err(_) => continue,
        };
        for item in rd.flatten() {
            let name = item.file_name().to_string_lossy().to_string();
            if name.starts_with('.') {
                continue;
            }
            let path = item.path();
            let meta = match item.metadata() {
                Ok(m) => m,
                Err(_) => continue,
            };
            if meta.is_dir() {
                if depth < MAX_SCAN_DEPTH && !should_skip_dir(&path) {
                    stack.push((path, depth + 1));
                }
                continue;
            }
            let ext = ext_lower(&path);
            if matches_category(&ext, &cat) {
                results.push(FileEntry {
                    name,
                    path: path.to_string_lossy().to_string(),
                    is_dir: false,
                    size: meta.len(),
                    ext,
                    item_count: None,
                    modified: modified_secs(&meta),
                });
            }
        }
    }

    results.sort_by(|a, b| b.modified.cmp(&a.modified));
    results.truncate(MAX_CATEGORY_RESULTS);
    results
}

#[tauri::command]
fn search_files(query: String) -> Vec<FileEntry> {
    let needle = query.trim().to_lowercase();
    if needle.is_empty() {
        return Vec::new();
    }
    let root = PathBuf::from(storage_root());
    let mut stack = vec![(root, 0usize)];
    let mut visited_dirs = 0usize;
    let mut results = Vec::new();

    while let Some((dir, depth)) = stack.pop() {
        if visited_dirs >= MAX_SCAN_DIRS || results.len() >= MAX_SEARCH_RESULTS {
            break;
        }
        visited_dirs += 1;

        let rd = match fs::read_dir(&dir) {
            Ok(r) => r,
            Err(_) => continue,
        };
        for item in rd.flatten() {
            if results.len() >= MAX_SEARCH_RESULTS {
                break;
            }
            let name = item.file_name().to_string_lossy().to_string();
            if name.starts_with('.') {
                continue;
            }
            let path = item.path();
            let meta = match item.metadata() {
                Ok(m) => m,
                Err(_) => continue,
            };
            let is_dir = meta.is_dir();
            if name.to_lowercase().contains(&needle) {
                results.push(FileEntry {
                    name,
                    path: path.to_string_lossy().to_string(),
                    is_dir,
                    size: if is_dir { 0 } else { meta.len() },
                    ext: if is_dir {
                        String::new()
                    } else {
                        ext_lower(&path)
                    },
                    item_count: if is_dir {
                        Some(count_visible_children(&path))
                    } else {
                        None
                    },
                    modified: modified_secs(&meta),
                });
            }
            if is_dir && depth < MAX_SCAN_DEPTH && !should_skip_dir(&path) {
                stack.push((path, depth + 1));
            }
        }
    }

    results.sort_by(|a, b| match (a.is_dir, b.is_dir) {
        (true, false) => std::cmp::Ordering::Less,
        (false, true) => std::cmp::Ordering::Greater,
        _ => a.name.to_lowercase().cmp(&b.name.to_lowercase()),
    });
    results
}

fn validate_entry_name(name: &str) -> Result<String, String> {
    let trimmed = name.trim();
    if trimmed.is_empty() {
        return Err("Name cannot be empty".to_string());
    }
    if trimmed == "." || trimmed == ".." || trimmed.contains('/') || trimmed.contains('\\') {
        return Err("Invalid name".to_string());
    }
    Ok(trimmed.to_string())
}

#[tauri::command]
fn create_folder(parent: String, name: String) -> Result<String, String> {
    let clean = validate_entry_name(&name)?;
    let target = Path::new(&parent).join(&clean);
    fs::create_dir(&target).map_err(|e| format!("Failed to create folder: {e}"))?;
    Ok(target.to_string_lossy().to_string())
}

#[tauri::command]
fn create_file(parent: String, name: String) -> Result<String, String> {
    let clean = validate_entry_name(&name)?;
    let target = Path::new(&parent).join(&clean);
    if target.exists() {
        return Err("File already exists".to_string());
    }
    fs::File::create(&target).map_err(|e| format!("Failed to create file: {e}"))?;
    Ok(target.to_string_lossy().to_string())
}

fn unique_dest_path(dest_dir: &Path, name: &str) -> PathBuf {
    let candidate = dest_dir.join(name);
    if !candidate.exists() {
        return candidate;
    }
    let p = Path::new(name);
    let stem = p.file_stem().and_then(|s| s.to_str()).unwrap_or(name);
    let ext = p.extension().and_then(|s| s.to_str()).unwrap_or("");
    for i in 1..1000 {
        let next = if ext.is_empty() {
            format!("{stem} ({i})")
        } else {
            format!("{stem} ({i}).{ext}")
        };
        let path = dest_dir.join(next);
        if !path.exists() {
            return path;
        }
    }
    dest_dir.join(format!("{name}_{}", now_secs()))
}

#[tauri::command]
fn copy_entry(src: String, dest_dir: String) -> Result<String, String> {
    let src_path = Path::new(&src);
    if !src_path.exists() {
        return Err("Source does not exist".to_string());
    }
    let dst_dir = Path::new(&dest_dir);
    if !dst_dir.is_dir() {
        return Err("Destination folder does not exist".to_string());
    }
    if src_path.is_dir() && dst_dir.starts_with(src_path) {
        return Err("Cannot copy a folder into itself".to_string());
    }
    let name = src_path
        .file_name()
        .and_then(|n| n.to_str())
        .ok_or_else(|| "Invalid source name".to_string())?;
    let target = unique_dest_path(dst_dir, name);
    if src_path.is_dir() {
        copy_dir_recursive(src_path, &target).map_err(|e| format!("Failed to copy folder: {e}"))?;
    } else {
        fs::copy(src_path, &target).map_err(|e| format!("Failed to copy file: {e}"))?;
    }
    Ok(target.to_string_lossy().to_string())
}

#[tauri::command]
fn move_entry(src: String, dest_dir: String) -> Result<String, String> {
    let src_path = Path::new(&src);
    if !src_path.exists() {
        return Err("Source does not exist".to_string());
    }
    let dst_dir = Path::new(&dest_dir);
    if !dst_dir.is_dir() {
        return Err("Destination folder does not exist".to_string());
    }
    if src_path.is_dir() && dst_dir.starts_with(src_path) {
        return Err("Cannot move a folder into itself".to_string());
    }
    let name = src_path
        .file_name()
        .and_then(|n| n.to_str())
        .ok_or_else(|| "Invalid source name".to_string())?;
    let target = unique_dest_path(dst_dir, name);
    move_path(src_path, &target)?;
    Ok(target.to_string_lossy().to_string())
}

#[derive(Serialize)]
pub struct EntryInfo {
    pub name: String,
    pub path: String,
    pub is_dir: bool,
    pub size: u64,
    pub ext: String,
    pub modified: u64,
    pub item_count: usize,
    pub readonly: bool,
}

fn dir_size_bounded(root: &Path, max_files: usize) -> (u64, usize) {
    let mut total = 0u64;
    let mut count = 0usize;
    let mut stack = vec![root.to_path_buf()];
    while let Some(dir) = stack.pop() {
        let rd = match fs::read_dir(&dir) {
            Ok(r) => r,
            Err(_) => continue,
        };
        for item in rd.flatten() {
            if count >= max_files {
                return (total, count);
            }
            let p = item.path();
            if let Ok(m) = item.metadata() {
                count += 1;
                if m.is_dir() {
                    stack.push(p);
                } else {
                    total = total.saturating_add(m.len());
                }
            }
        }
    }
    (total, count)
}

#[tauri::command]
fn get_entry_info(path: String) -> Result<EntryInfo, String> {
    let p = Path::new(&path);
    let meta = fs::metadata(p).map_err(|e| format!("Cannot read info: {e}"))?;
    let is_dir = meta.is_dir();
    let name = p
        .file_name()
        .and_then(|n| n.to_str())
        .unwrap_or(&path)
        .to_string();
    let (size, item_count) = if is_dir {
        dir_size_bounded(p, 5000)
    } else {
        (meta.len(), 0)
    };
    let ext = if is_dir { String::new() } else { ext_lower(p) };
    Ok(EntryInfo {
        name,
        path,
        is_dir,
        size,
        ext,
        modified: modified_secs(&meta),
        item_count,
        readonly: meta.permissions().readonly(),
    })
}

#[tauri::command]
fn rename_entry(old_path: String, new_name: String) -> Result<String, String> {
    let clean = validate_entry_name(&new_name)?;
    let old = Path::new(&old_path);
    let parent = old.parent().ok_or_else(|| "Invalid path".to_string())?;
    let target = parent.join(clean);
    fs::rename(old, &target).map_err(|e| format!("Failed to rename: {e}"))?;
    Ok(target.to_string_lossy().to_string())
}

#[tauri::command]
fn delete_entry(path: String) -> Result<(), String> {
    let target = Path::new(&path);
    if !target.exists() {
        return Err("Item does not exist".to_string());
    }
    if target.is_dir() {
        fs::remove_dir_all(target).map_err(|e| format!("Failed to delete folder: {e}"))
    } else {
        fs::remove_file(target).map_err(|e| format!("Failed to delete file: {e}"))
    }
}

#[tauri::command]
fn read_text_preview(path: String) -> Result<String, String> {
    let file = fs::File::open(&path).map_err(|e| format!("Cannot open file: {e}"))?;
    let mut buf = Vec::with_capacity(MAX_PREVIEW_BYTES.min(8192));
    file.take(MAX_PREVIEW_BYTES as u64)
        .read_to_end(&mut buf)
        .map_err(|e| format!("Cannot read file: {e}"))?;
    Ok(String::from_utf8_lossy(&buf).into_owned())
}

#[derive(Serialize, Deserialize, Clone)]
pub struct TrashEntry {
    pub id: String,
    pub name: String,
    pub original_path: String,
    pub trashed_name: String,
    pub is_dir: bool,
    pub size: u64,
    pub ext: String,
    pub deleted_at: u64,
}

fn trash_dir() -> PathBuf {
    PathBuf::from(storage_root()).join(TRASH_DIR_NAME)
}

fn trash_index_path() -> PathBuf {
    trash_dir().join(TRASH_INDEX_NAME)
}

fn now_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

fn now_millis() -> u128 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis())
        .unwrap_or(0)
}

fn load_trash_index() -> Vec<TrashEntry> {
    let idx = trash_index_path();
    let data = match fs::read_to_string(idx) {
        Ok(s) => s,
        Err(_) => return Vec::new(),
    };
    serde_json::from_str(&data).unwrap_or_default()
}

fn save_trash_index(items: &[TrashEntry]) -> Result<(), String> {
    let dir = trash_dir();
    fs::create_dir_all(&dir).map_err(|e| format!("Failed to create trash dir: {e}"))?;
    let json = serde_json::to_string(items).map_err(|e| format!("Serialize error: {e}"))?;
    fs::write(trash_index_path(), json).map_err(|e| format!("Failed to save trash index: {e}"))
}

fn sanitize_trash_component(name: &str) -> String {
    name.chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || c == '.' || c == '-' || c == '_' {
                c
            } else {
                '_'
            }
        })
        .collect()
}

fn remove_path_any(target: &Path) -> Result<(), String> {
    if !target.exists() {
        return Ok(());
    }
    if target.is_dir() {
        fs::remove_dir_all(target).map_err(|e| format!("Failed to delete folder: {e}"))
    } else {
        fs::remove_file(target).map_err(|e| format!("Failed to delete file: {e}"))
    }
}

fn copy_dir_recursive(src: &Path, dst: &Path) -> std::io::Result<()> {
    fs::create_dir_all(dst)?;
    for entry in fs::read_dir(src)? {
        let entry = entry?;
        let ty = entry.file_type()?;
        let to = dst.join(entry.file_name());
        if ty.is_dir() {
            copy_dir_recursive(&entry.path(), &to)?;
        } else {
            fs::copy(entry.path(), to)?;
        }
    }
    Ok(())
}

fn move_path(src: &Path, dst: &Path) -> Result<(), String> {
    match fs::rename(src, dst) {
        Ok(()) => Ok(()),
        Err(_) => {
            if src.is_dir() {
                copy_dir_recursive(src, dst)
                    .map_err(|e| format!("Failed to move folder: {e}"))?;
                fs::remove_dir_all(src).map_err(|e| format!("Failed to clean source: {e}"))
            } else {
                fs::copy(src, dst).map_err(|e| format!("Failed to copy file: {e}"))?;
                fs::remove_file(src).map_err(|e| format!("Failed to remove source: {e}"))
            }
        }
    }
}

#[tauri::command]
fn move_to_trash(path: String) -> Result<TrashEntry, String> {
    let src = Path::new(&path);
    if !src.exists() {
        return Err("Item does not exist".to_string());
    }
    let dir = trash_dir();
    if src == dir || src.starts_with(&dir) {
        return Err("Item is already in Recycle Bin".to_string());
    }
    fs::create_dir_all(&dir).map_err(|e| format!("Failed to create Recycle Bin: {e}"))?;

    let meta = fs::metadata(src).map_err(|e| format!("Cannot read metadata: {e}"))?;
    let name = src
        .file_name()
        .and_then(|n| n.to_str())
        .ok_or_else(|| "Invalid file name".to_string())?
        .to_string();
    let is_dir = meta.is_dir();
    let size = if is_dir { 0 } else { meta.len() };
    let ext = if is_dir { String::new() } else { ext_lower(src) };
    let id = format!("{}", now_millis());
    let trashed_name = format!("{}_{}", id, sanitize_trash_component(&name));
    let dst = dir.join(&trashed_name);

    move_path(src, &dst)?;

    let entry = TrashEntry {
        id,
        name,
        original_path: path,
        trashed_name,
        is_dir,
        size,
        ext,
        deleted_at: now_secs(),
    };

    let mut items = load_trash_index();
    items.insert(0, entry.clone());
    save_trash_index(&items)?;
    Ok(entry)
}

#[tauri::command]
fn list_trash() -> Vec<TrashEntry> {
    let dir = trash_dir();
    let mut items: Vec<TrashEntry> = load_trash_index()
        .into_iter()
        .filter(|e| dir.join(&e.trashed_name).exists())
        .collect();
    items.sort_by(|a, b| b.deleted_at.cmp(&a.deleted_at));
    items
}

#[tauri::command]
fn get_trash_count() -> usize {
    list_trash().len()
}

#[tauri::command]
fn restore_from_trash(id: String) -> Result<String, String> {
    let mut items = load_trash_index();
    let pos = items
        .iter()
        .position(|e| e.id == id)
        .ok_or_else(|| "Item not found in Recycle Bin".to_string())?;
    let entry = items.remove(pos);
    let src = trash_dir().join(&entry.trashed_name);
    if !src.exists() {
        let _ = save_trash_index(&items);
        return Err("Trashed file is missing".to_string());
    }

    let mut dst = PathBuf::from(&entry.original_path);
    if let Some(parent) = dst.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("Cannot recreate folder: {e}"))?;
    }
    if dst.exists() {
        let parent = dst.parent().unwrap_or_else(|| Path::new("."));
        let stem = dst
            .file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or(&entry.name);
        let suffix = if entry.ext.is_empty() {
            String::new()
        } else {
            format!(".{}", entry.ext)
        };
        dst = parent.join(format!("{}_restored_{}{}", stem, now_secs(), suffix));
    }

    move_path(&src, &dst)?;
    save_trash_index(&items)?;
    Ok(dst.to_string_lossy().to_string())
}

#[tauri::command]
fn delete_from_trash(id: String) -> Result<(), String> {
    let mut items = load_trash_index();
    let pos = items
        .iter()
        .position(|e| e.id == id)
        .ok_or_else(|| "Item not found in Recycle Bin".to_string())?;
    let entry = items.remove(pos);
    let target = trash_dir().join(&entry.trashed_name);
    remove_path_any(&target)?;
    save_trash_index(&items)?;
    Ok(())
}

#[tauri::command]
fn empty_trash() -> Result<usize, String> {
    let items = load_trash_index();
    let count = items.len();
    let dir = trash_dir();
    if dir.exists() {
        for entry in fs::read_dir(&dir).map_err(|e| format!("Cannot read Recycle Bin: {e}"))? {
            if let Ok(item) = entry {
                let _ = remove_path_any(&item.path());
            }
        }
    }
    save_trash_index(&[])?;
    Ok(count)
}

#[derive(Serialize)]
pub struct CategoryBreakdown {
    pub picture_bytes: u64,
    pub video_bytes: u64,
    pub audio_bytes: u64,
    pub docs_bytes: u64,
    pub apps_bytes: u64,
    pub other_bytes: u64,
}

#[tauri::command]
fn get_category_breakdown() -> CategoryBreakdown {
    let root = PathBuf::from(storage_root());
    let mut stack = vec![(root, 0usize)];
    let mut visited = 0usize;
    let mut b = CategoryBreakdown {
        picture_bytes: 0,
        video_bytes: 0,
        audio_bytes: 0,
        docs_bytes: 0,
        apps_bytes: 0,
        other_bytes: 0,
    };

    while let Some((dir, depth)) = stack.pop() {
        if visited >= MAX_BREAKDOWN_DIRS {
            break;
        }
        visited += 1;
        let rd = match fs::read_dir(&dir) {
            Ok(r) => r,
            Err(_) => continue,
        };
        for item in rd.flatten() {
            let name = item.file_name().to_string_lossy().to_string();
            if name == TRASH_DIR_NAME {
                continue;
            }
            let ft = match item.file_type() {
                Ok(t) => t,
                Err(_) => continue,
            };
            if ft.is_symlink() {
                continue;
            }
            let p = item.path();
            if ft.is_dir() {
                if depth < MAX_BREAKDOWN_DEPTH && !should_skip_dir(&p) {
                    stack.push((p, depth + 1));
                }
                continue;
            }
            if !ft.is_file() {
                continue;
            }
            let len = item.metadata().map(|m| m.len()).unwrap_or(0);
            let ext = ext_lower(&p);
            if matches_category(&ext, "picture") {
                b.picture_bytes = b.picture_bytes.saturating_add(len);
            } else if matches_category(&ext, "video") {
                b.video_bytes = b.video_bytes.saturating_add(len);
            } else if matches_category(&ext, "audio") {
                b.audio_bytes = b.audio_bytes.saturating_add(len);
            } else if matches_category(&ext, "docs") {
                b.docs_bytes = b.docs_bytes.saturating_add(len);
            } else if matches_category(&ext, "apps") {
                b.apps_bytes = b.apps_bytes.saturating_add(len);
            } else {
                b.other_bytes = b.other_bytes.saturating_add(len);
            }
        }
    }
    b
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tauri::Builder::default()
        .invoke_handler(tauri::generate_handler![
            get_storage_info,
            get_category_breakdown,
            list_dir,
            scan_category,
            search_files,
            create_folder,
            create_file,
            rename_entry,
            copy_entry,
            move_entry,
            get_entry_info,
            delete_entry,
            read_text_preview,
            move_to_trash,
            list_trash,
            get_trash_count,
            restore_from_trash,
            delete_from_trash,
            empty_trash,
        ])
        .run(tauri::generate_context!())
        .expect("error while running Zomo File");
}

#include <jni.h>
#include <algorithm>
#include <cctype>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dirent.h>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

namespace fable_devtools {

struct CtorEntry {
    std::string name;
    int64_t count = 0;
    int64_t bytes = 0;
};

struct IndexedSnapshot {
    std::string id;
    int64_t timestampMs = 0;
    int64_t totalObjects = 0;
    int64_t totalBytes = 0;
    int64_t domNodes = 0;
    int64_t detachedDom = 0;
    int64_t arrayBufferBytes = 0;
    int64_t wasmBytes = 0;
    int64_t jsHeapUsed = 0;
    int64_t jsHeapTotal = 0;
    int64_t jsHeapLimit = 0;
    std::unordered_map<std::string, CtorEntry> ctors;
};

static std::mutex g_snap_mtx;
static std::vector<IndexedSnapshot> g_snapshots;
static constexpr size_t MAX_SNAPSHOTS = 8;

static std::string json_escape(const std::string& in) {
    std::string out;
    out.reserve(in.size() + 8);
    for (unsigned char c : in) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    std::snprintf(buf, sizeof(buf), "\\u%04x", static_cast<unsigned>(c));
                    out += buf;
                } else {
                    out.push_back(static_cast<char>(c));
                }
        }
    }
    return out;
}

static bool extract_int64_field(const std::string& json, const char* key, int64_t& out) {
    std::string pat = std::string("\"") + key + "\"";
    size_t pos = json.find(pat);
    if (pos == std::string::npos) return false;
    pos = json.find(':', pos + pat.size());
    if (pos == std::string::npos) return false;
    pos++;
    while (pos < json.size() && std::isspace(static_cast<unsigned char>(json[pos]))) pos++;
    if (pos >= json.size()) return false;
    char* endp = nullptr;
    long long v = std::strtoll(json.c_str() + pos, &endp, 10);
    if (endp == json.c_str() + pos) return false;
    out = static_cast<int64_t>(v);
    return true;
}

static bool extract_string_at(const std::string& json, size_t start, size_t limit, const char* key, std::string& out) {
    std::string pat = std::string("\"") + key + "\"";
    size_t pos = json.find(pat, start);
    if (pos == std::string::npos || pos >= limit) return false;
    pos = json.find(':', pos + pat.size());
    if (pos == std::string::npos || pos >= limit) return false;
    pos = json.find('"', pos + 1);
    if (pos == std::string::npos || pos >= limit) return false;
    pos++;
    std::string res;
    res.reserve(48);
    while (pos < limit && json[pos] != '"') {
        if (json[pos] == '\\' && pos + 1 < limit) {
            pos++;
            res.push_back(json[pos]);
        } else {
            res.push_back(json[pos]);
        }
        pos++;
    }
    out = res;
    return true;
}

static bool extract_int64_at(const std::string& json, size_t start, size_t limit, const char* key, int64_t& out) {
    std::string pat = std::string("\"") + key + "\"";
    size_t pos = json.find(pat, start);
    if (pos == std::string::npos || pos >= limit) return false;
    pos = json.find(':', pos + pat.size());
    if (pos == std::string::npos || pos >= limit) return false;
    pos++;
    while (pos < limit && std::isspace(static_cast<unsigned char>(json[pos]))) pos++;
    if (pos >= limit) return false;
    char* endp = nullptr;
    long long v = std::strtoll(json.c_str() + pos, &endp, 10);
    if (endp == json.c_str() + pos) return false;
    out = static_cast<int64_t>(v);
    return true;
}

static IndexedSnapshot parse_and_index(const std::string& id, const std::string& json) {
    IndexedSnapshot snap;
    snap.id = id;
    extract_int64_field(json, "ts", snap.timestampMs);
    extract_int64_field(json, "domNodes", snap.domNodes);
    extract_int64_field(json, "detachedDom", snap.detachedDom);
    extract_int64_field(json, "abBytes", snap.arrayBufferBytes);
    extract_int64_field(json, "wasmBytes", snap.wasmBytes);
    extract_int64_field(json, "jsHeapUsed", snap.jsHeapUsed);
    extract_int64_field(json, "jsHeapTotal", snap.jsHeapTotal);
    extract_int64_field(json, "jsHeapLimit", snap.jsHeapLimit);

    // Parse "ctors":[ {"n":"Object","c":120,"b":14400}, ... ]
    size_t arrPos = json.find("\"ctors\"");
    if (arrPos != std::string::npos) {
        size_t lb = json.find('[', arrPos);
        size_t rb = (lb != std::string::npos) ? json.find(']', lb) : std::string::npos;
        if (lb != std::string::npos && rb != std::string::npos && rb > lb) {
            size_t cur = lb + 1;
            int guard = 0;
            while (cur < rb && guard < 4096) {
                guard++;
                size_t ob = json.find('{', cur);
                if (ob == std::string::npos || ob >= rb) break;
                size_t cb = json.find('}', ob);
                if (cb == std::string::npos || cb > rb) break;
                std::string name;
                int64_t cnt = 0;
                int64_t bytes = 0;
                if (extract_string_at(json, ob, cb, "n", name) && !name.empty()) {
                    extract_int64_at(json, ob, cb, "c", cnt);
                    extract_int64_at(json, ob, cb, "b", bytes);
                    if (cnt < 0) cnt = 0;
                    if (bytes < 0) bytes = 0;
                    auto& e = snap.ctors[name];
                    e.name = name;
                    e.count += cnt;
                    e.bytes += bytes;
                    snap.totalObjects += cnt;
                    snap.totalBytes += bytes;
                }
                cur = cb + 1;
            }
        }
    }
    return snap;
}

static std::string index_snapshot_impl(const std::string& id, const std::string& raw_json) {
    IndexedSnapshot snap = parse_and_index(id, raw_json);
    std::vector<CtorEntry> sorted;
    sorted.reserve(snap.ctors.size());
    for (const auto& kv : snap.ctors) sorted.push_back(kv.second);
    std::sort(sorted.begin(), sorted.end(), [](const CtorEntry& a, const CtorEntry& b) {
        if (a.bytes != b.bytes) return a.bytes > b.bytes;
        return a.count > b.count;
    });

    {
        std::lock_guard<std::mutex> lk(g_snap_mtx);
        g_snapshots.erase(
            std::remove_if(g_snapshots.begin(), g_snapshots.end(),
                           [&id](const IndexedSnapshot& s) { return s.id == id; }),
            g_snapshots.end());
        if (g_snapshots.size() >= MAX_SNAPSHOTS) {
            g_snapshots.erase(g_snapshots.begin());
        }
        g_snapshots.push_back(snap);
    }

    std::string out;
    out.reserve(2048);
    char hdr[512];
    std::snprintf(
        hdr, sizeof(hdr),
        "{\"ok\":true,\"id\":\"%s\",\"ts\":%lld,\"totalObjects\":%lld,\"totalBytes\":%lld,"
        "\"domNodes\":%lld,\"detachedDom\":%lld,\"abBytes\":%lld,\"wasmBytes\":%lld,"
        "\"jsHeapUsed\":%lld,\"jsHeapTotal\":%lld,\"jsHeapLimit\":%lld,\"ctorKinds\":%zu,\"top\":[",
        json_escape(snap.id).c_str(),
        static_cast<long long>(snap.timestampMs),
        static_cast<long long>(snap.totalObjects),
        static_cast<long long>(snap.totalBytes),
        static_cast<long long>(snap.domNodes),
        static_cast<long long>(snap.detachedDom),
        static_cast<long long>(snap.arrayBufferBytes),
        static_cast<long long>(snap.wasmBytes),
        static_cast<long long>(snap.jsHeapUsed),
        static_cast<long long>(snap.jsHeapTotal),
        static_cast<long long>(snap.jsHeapLimit),
        sorted.size());
    out += hdr;

    const size_t limit = std::min<size_t>(sorted.size(), 40);
    for (size_t i = 0; i < limit; i++) {
        if (i > 0) out.push_back(',');
        char row[256];
        std::snprintf(row, sizeof(row),
                      "{\"n\":\"%s\",\"c\":%lld,\"b\":%lld}",
                      json_escape(sorted[i].name).c_str(),
                      static_cast<long long>(sorted[i].count),
                      static_cast<long long>(sorted[i].bytes));
        out += row;
    }
    out += "]}";
    return out;
}

static std::string diff_snapshots_impl(const std::string& base_id, const std::string& target_id) {
    IndexedSnapshot baseCopy;
    IndexedSnapshot targetCopy;
    bool foundBase = false;
    bool foundTarget = false;
    {
        std::lock_guard<std::mutex> lk(g_snap_mtx);
        for (const auto& s : g_snapshots) {
            if (s.id == base_id) { baseCopy = s; foundBase = true; }
            if (s.id == target_id) { targetCopy = s; foundTarget = true; }
        }
    }
    if (!foundBase || !foundTarget) {
        return "{\"ok\":false,\"error\":\"snapshot_not_found\"}";
    }

    struct DiffRow {
        std::string name;
        int64_t deltaCount = 0;
        int64_t deltaBytes = 0;
        int64_t newCount = 0;
        int64_t newBytes = 0;
    };

    std::unordered_map<std::string, DiffRow> map;
    for (const auto& kv : targetCopy.ctors) {
        DiffRow r;
        r.name = kv.first;
        r.newCount = kv.second.count;
        r.newBytes = kv.second.bytes;
        r.deltaCount = kv.second.count;
        r.deltaBytes = kv.second.bytes;
        map[kv.first] = r;
    }
    for (const auto& kv : baseCopy.ctors) {
        auto it = map.find(kv.first);
        if (it != map.end()) {
            it->second.deltaCount -= kv.second.count;
            it->second.deltaBytes -= kv.second.bytes;
        } else {
            DiffRow r;
            r.name = kv.first;
            r.deltaCount = -kv.second.count;
            r.deltaBytes = -kv.second.bytes;
            map[kv.first] = r;
        }
    }

    std::vector<DiffRow> rows;
    rows.reserve(map.size());
    for (const auto& kv : map) {
        if (kv.second.deltaCount != 0 || kv.second.deltaBytes != 0) {
            rows.push_back(kv.second);
        }
    }
    std::sort(rows.begin(), rows.end(), [](const DiffRow& a, const DiffRow& b) {
        if (a.deltaBytes != b.deltaBytes) return a.deltaBytes > b.deltaBytes;
        return a.deltaCount > b.deltaCount;
    });

    const int64_t dObj = targetCopy.totalObjects - baseCopy.totalObjects;
    const int64_t dBytes = targetCopy.totalBytes - baseCopy.totalBytes;
    const int64_t dDom = targetCopy.domNodes - baseCopy.domNodes;
    const int64_t dDetached = targetCopy.detachedDom - baseCopy.detachedDom;
    const int64_t dAb = targetCopy.arrayBufferBytes - baseCopy.arrayBufferBytes;
    const int64_t dWasm = targetCopy.wasmBytes - baseCopy.wasmBytes;

    std::string out;
    out.reserve(2048);
    char hdr[512];
    std::snprintf(
        hdr, sizeof(hdr),
        "{\"ok\":true,\"baseId\":\"%s\",\"targetId\":\"%s\","
        "\"deltaObjects\":%lld,\"deltaBytes\":%lld,\"deltaDom\":%lld,"
        "\"deltaDetachedDom\":%lld,\"deltaAbBytes\":%lld,\"deltaWasmBytes\":%lld,\"deltas\":[",
        json_escape(base_id).c_str(),
        json_escape(target_id).c_str(),
        static_cast<long long>(dObj),
        static_cast<long long>(dBytes),
        static_cast<long long>(dDom),
        static_cast<long long>(dDetached),
        static_cast<long long>(dAb),
        static_cast<long long>(dWasm));
    out += hdr;

    const size_t limit = std::min<size_t>(rows.size(), 30);
    for (size_t i = 0; i < limit; i++) {
        if (i > 0) out.push_back(',');
        char rbuf[300];
        std::snprintf(
            rbuf, sizeof(rbuf),
            "{\"n\":\"%s\",\"dc\":%lld,\"db\":%lld,\"c\":%lld,\"b\":%lld}",
            json_escape(rows[i].name).c_str(),
            static_cast<long long>(rows[i].deltaCount),
            static_cast<long long>(rows[i].deltaBytes),
            static_cast<long long>(rows[i].newCount),
            static_cast<long long>(rows[i].newBytes));
        out += rbuf;
    }
    out += "]}";
    return out;
}

static std::string read_proc_mem_stats_impl() {
    int64_t vmRssKb = 0;
    int64_t vmSizeKb = 0;
    int64_t vmDataKb = 0;
    int64_t vmSwapKb = 0;
    int64_t threads = 0;
    int64_t fdCount = 0;

    if (FILE* f = std::fopen("/proc/self/status", "r")) {
        char line[256];
        while (std::fgets(line, sizeof(line), f)) {
            long long v = 0;
            if (std::sscanf(line, "VmRSS: %lld kB", &v) == 1) vmRssKb = v;
            else if (std::sscanf(line, "VmSize: %lld kB", &v) == 1) vmSizeKb = v;
            else if (std::sscanf(line, "VmData: %lld kB", &v) == 1) vmDataKb = v;
            else if (std::sscanf(line, "VmSwap: %lld kB", &v) == 1) vmSwapKb = v;
            else if (std::sscanf(line, "Threads: %lld", &v) == 1) threads = v;
        }
        std::fclose(f);
    }
    if (DIR* d = opendir("/proc/self/fd")) {
        while (struct dirent* ent = readdir(d)) {
            if (ent->d_name[0] != '.') fdCount++;
        }
        closedir(d);
    }

    char buf[320];
    std::snprintf(
        buf, sizeof(buf),
        "{\"ok\":true,\"vmRssKb\":%lld,\"vmSizeKb\":%lld,\"vmDataKb\":%lld,"
        "\"vmSwapKb\":%lld,\"threads\":%lld,\"fdCount\":%lld}",
        static_cast<long long>(vmRssKb),
        static_cast<long long>(vmSizeKb),
        static_cast<long long>(vmDataKb),
        static_cast<long long>(vmSwapKb),
        static_cast<long long>(threads),
        static_cast<long long>(fdCount));
    return std::string(buf);
}

static void clear_snapshots_impl() {
    std::lock_guard<std::mutex> lk(g_snap_mtx);
    g_snapshots.clear();
}

} // namespace fable_devtools

static std::string jstr_to_std(JNIEnv* env, jstring s) {
    if (!env || !s) return {};
    const char* c = env->GetStringUTFChars(s, nullptr);
    if (!c) return {};
    std::string out(c);
    env->ReleaseStringUTFChars(s, c);
    return out;
}

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_fable_browser_engine_NativeDevToolsCore_nativeIndexHeapSnapshot(
    JNIEnv* env, jobject /*thiz*/, jstring jId, jstring jRawJson) {
    std::string res = fable_devtools::index_snapshot_impl(
        jstr_to_std(env, jId), jstr_to_std(env, jRawJson));
    return env->NewStringUTF(res.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_fable_browser_engine_NativeDevToolsCore_nativeDiffHeapSnapshots(
    JNIEnv* env, jobject /*thiz*/, jstring jBaseId, jstring jTargetId) {
    std::string res = fable_devtools::diff_snapshots_impl(
        jstr_to_std(env, jBaseId), jstr_to_std(env, jTargetId));
    return env->NewStringUTF(res.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_fable_browser_engine_NativeDevToolsCore_nativeReadProcessMemStats(
    JNIEnv* env, jobject /*thiz*/) {
    std::string res = fable_devtools::read_proc_mem_stats_impl();
    return env->NewStringUTF(res.c_str());
}

JNIEXPORT void JNICALL
Java_com_fable_browser_engine_NativeDevToolsCore_nativeClearHeapSnapshots(
    JNIEnv* /*env*/, jobject /*thiz*/) {
    fable_devtools::clear_snapshots_impl();
}

} // extern "C"

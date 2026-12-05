#include <jni.h>
#include <algorithm>
#include <cctype>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dirent.h>
#include <unistd.h>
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
    std::vector<std::string> retainers;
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
    res.reserve(64);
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

static void extract_string_array_field(const std::string& json, const char* key, std::vector<std::string>& out, size_t maxItems) {
    std::string pat = std::string("\"") + key + "\"";
    size_t pos = json.find(pat);
    if (pos == std::string::npos) return;
    size_t lb = json.find('[', pos + pat.size());
    if (lb == std::string::npos) return;
    size_t rb = json.find(']', lb + 1);
    if (rb == std::string::npos) return;
    size_t cur = lb + 1;
    while (cur < rb && out.size() < maxItems) {
        size_t q1 = json.find('"', cur);
        if (q1 == std::string::npos || q1 >= rb) break;
        q1++;
        std::string item;
        while (q1 < rb && json[q1] != '"') {
            if (json[q1] == '\\' && q1 + 1 < rb) { q1++; item.push_back(json[q1]); }
            else item.push_back(json[q1]);
            q1++;
        }
        if (!item.empty()) out.push_back(item);
        cur = q1 + 1;
    }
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
    extract_string_array_field(json, "retainers", snap.retainers, 16);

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
    out.reserve(2560);
    char hdr[576];
    std::snprintf(
        hdr, sizeof(hdr),
        "{\"ok\":true,\"id\":\"%s\",\"ts\":%lld,\"totalObjects\":%lld,\"totalBytes\":%lld,"
        "\"domNodes\":%lld,\"detachedDom\":%lld,\"abBytes\":%lld,\"wasmBytes\":%lld,"
        "\"jsHeapUsed\":%lld,\"jsHeapTotal\":%lld,\"jsHeapLimit\":%lld,\"ctorKinds\":%zu,\"retainers\":[",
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

    for (size_t i = 0; i < snap.retainers.size() && i < 12; i++) {
        if (i > 0) out.push_back(',');
        out.push_back('"');
        out += json_escape(snap.retainers[i]);
        out.push_back('"');
    }
    out += "],\"top\":[";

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

    int leakScore = 0;
    if (dDetached > 0) leakScore += std::min<int>(50, static_cast<int>(dDetached * 12));
    if (dObj > 100) leakScore += std::min<int>(30, static_cast<int>(dObj / 20));
    if (dBytes > 65536) leakScore += std::min<int>(20, static_cast<int>(dBytes / 65536));
    if (leakScore > 100) leakScore = 100;

    std::string out;
    out.reserve(2048);
    char hdr[576];
    std::snprintf(
        hdr, sizeof(hdr),
        "{\"ok\":true,\"baseId\":\"%s\",\"targetId\":\"%s\","
        "\"deltaObjects\":%lld,\"deltaBytes\":%lld,\"deltaDom\":%lld,"
        "\"deltaDetachedDom\":%lld,\"deltaAbBytes\":%lld,\"deltaWasmBytes\":%lld,\"leakScore\":%d,\"deltas\":[",
        json_escape(base_id).c_str(),
        json_escape(target_id).c_str(),
        static_cast<long long>(dObj),
        static_cast<long long>(dBytes),
        static_cast<long long>(dDom),
        static_cast<long long>(dDetached),
        static_cast<long long>(dAb),
        static_cast<long long>(dWasm),
        leakScore);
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
    int64_t vmRssKb = 0, vmSizeKb = 0, vmDataKb = 0, vmSwapKb = 0, threads = 0, fdCount = 0;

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

// Level 4 Native Engine Diagnostics: /proc/self/smaps_rollup + /proc/self/stat + /proc/self/task threads
static std::string read_engine_diagnostics_impl() {
    int64_t pssKb = 0, privateDirtyKb = 0, sharedCleanKb = 0, swapPssKb = 0, anonKb = 0;
    int64_t utimeTicks = 0, stimeTicks = 0, minflt = 0, majflt = 0;
    int64_t vmRssKb = 0, threads = 0, fdCount = 0;

    if (FILE* f = std::fopen("/proc/self/smaps_rollup", "r")) {
        char line[256];
        while (std::fgets(line, sizeof(line), f)) {
            long long v = 0;
            if (std::sscanf(line, "Pss: %lld kB", &v) == 1) pssKb = v;
            else if (std::sscanf(line, "Private_Dirty: %lld kB", &v) == 1) privateDirtyKb = v;
            else if (std::sscanf(line, "Shared_Clean: %lld kB", &v) == 1) sharedCleanKb = v;
            else if (std::sscanf(line, "SwapPss: %lld kB", &v) == 1) swapPssKb = v;
            else if (std::sscanf(line, "Anonymous: %lld kB", &v) == 1) anonKb = v;
        }
        std::fclose(f);
    }

    if (FILE* f = std::fopen("/proc/self/status", "r")) {
        char line[256];
        while (std::fgets(line, sizeof(line), f)) {
            long long v = 0;
            if (std::sscanf(line, "VmRSS: %lld kB", &v) == 1) vmRssKb = v;
            else if (std::sscanf(line, "Threads: %lld", &v) == 1) threads = v;
        }
        std::fclose(f);
    }

    if (FILE* f = std::fopen("/proc/self/stat", "r")) {
        char line[1024];
        if (std::fgets(line, sizeof(line), f)) {
            const char* rp = std::strrchr(line, ')');
            if (rp && rp[1] == ' ') {
                char st = 0;
                long long ppid = 0, pgrp = 0, sess = 0, tty = 0, tpgid = 0;
                unsigned long long flags = 0, mnf = 0, cmnf = 0, mjf = 0, cmjf = 0, ut = 0, stt = 0;
                int n = std::sscanf(
                    rp + 2,
                    "%c %lld %lld %lld %lld %lld %llu %llu %llu %llu %llu %llu %llu",
                    &st, &ppid, &pgrp, &sess, &tty, &tpgid, &flags, &mnf, &cmnf, &mjf, &cmjf, &ut, &stt);
                if (n >= 13) {
                    minflt = static_cast<int64_t>(mnf);
                    majflt = static_cast<int64_t>(mjf);
                    utimeTicks = static_cast<int64_t>(ut);
                    stimeTicks = static_cast<int64_t>(stt);
                }
            }
        }
        std::fclose(f);
    }

    if (DIR* d = opendir("/proc/self/fd")) {
        while (struct dirent* ent = readdir(d)) {
            if (ent->d_name[0] != '.') fdCount++;
        }
        closedir(d);
    }

    std::unordered_map<std::string, int> threadGroups;
    if (DIR* d = opendir("/proc/self/task")) {
        int scanned = 0;
        while (struct dirent* ent = readdir(d)) {
            if (ent->d_name[0] == '.' || scanned >= 256) continue;
            scanned++;
            char path[320];
            std::snprintf(path, sizeof(path), "/proc/self/task/%s/comm", ent->d_name);
            if (FILE* tf = std::fopen(path, "r")) {
                char comm[64];
                if (std::fgets(comm, sizeof(comm), tf)) {
                    size_t len = std::strlen(comm);
                    while (len > 0 && (comm[len - 1] == '\n' || comm[len - 1] == '\r')) comm[--len] = '\0';
                    if (len > 0) threadGroups[std::string(comm)]++;
                }
                std::fclose(tf);
            }
        }
        closedir(d);
    }

    std::vector<std::pair<std::string, int>> sortedThreads(threadGroups.begin(), threadGroups.end());
    std::sort(sortedThreads.begin(), sortedThreads.end(), [](const auto& a, const auto& b) {
        if (a.second != b.second) return a.second > b.second;
        return a.first < b.first;
    });

    std::string out;
    out.reserve(1536);
    char hdr[512];
    std::snprintf(
        hdr, sizeof(hdr),
        "{\"ok\":true,\"pssKb\":%lld,\"privateDirtyKb\":%lld,\"sharedCleanKb\":%lld,"
        "\"swapPssKb\":%lld,\"anonKb\":%lld,\"vmRssKb\":%lld,\"threads\":%lld,\"fdCount\":%lld,"
        "\"utimeTicks\":%lld,\"stimeTicks\":%lld,\"minflt\":%lld,\"majflt\":%lld,\"threadGroups\":[",
        static_cast<long long>(pssKb),
        static_cast<long long>(privateDirtyKb),
        static_cast<long long>(sharedCleanKb),
        static_cast<long long>(swapPssKb),
        static_cast<long long>(anonKb),
        static_cast<long long>(vmRssKb),
        static_cast<long long>(threads),
        static_cast<long long>(fdCount),
        static_cast<long long>(utimeTicks),
        static_cast<long long>(stimeTicks),
        static_cast<long long>(minflt),
        static_cast<long long>(majflt));
    out += hdr;
    const size_t tlim = std::min<size_t>(sortedThreads.size(), 18);
    for (size_t i = 0; i < tlim; i++) {
        if (i > 0) out.push_back(',');
        char tb[160];
        std::snprintf(tb, sizeof(tb), "{\"n\":\"%s\",\"c\":%d}",
                      json_escape(sortedThreads[i].first).c_str(), sortedThreads[i].second);
        out += tb;
    }
    out += "]}";
    return out;
}

// Level 4 Native C++20 Flame Profile Aggregator
static std::string aggregate_flame_profile_impl(const std::string& raw_json) {
    struct NodeAgg {
        std::string name;
        std::string kind;
        int64_t selfMs = 0;
        int64_t hits = 0;
    };
    std::unordered_map<std::string, NodeAgg> map;
    int64_t totalMs = 0;

    size_t pos = 0;
    int guard = 0;
    while (pos < raw_json.size() && guard < 4096) {
        guard++;
        size_t ob = raw_json.find('{', pos);
        if (ob == std::string::npos) break;
        size_t cb = raw_json.find('}', ob);
        if (cb == std::string::npos) break;
        std::string name, kind;
        int64_t ms = 0;
        if (extract_string_at(raw_json, ob, cb, "n", name) && !name.empty()) {
            extract_string_at(raw_json, ob, cb, "k", kind);
            extract_int64_at(raw_json, ob, cb, "ms", ms);
            if (ms < 0) ms = 0;
            auto& entry = map[name];
            entry.name = name;
            if (entry.kind.empty()) entry.kind = kind.empty() ? "js" : kind;
            entry.selfMs += ms;
            entry.hits++;
            totalMs += ms;
        }
        pos = cb + 1;
    }

    std::vector<NodeAgg> rows;
    rows.reserve(map.size());
    for (const auto& kv : map) rows.push_back(kv.second);
    std::sort(rows.begin(), rows.end(), [](const NodeAgg& a, const NodeAgg& b) {
        if (a.selfMs != b.selfMs) return a.selfMs > b.selfMs;
        return a.hits > b.hits;
    });

    std::string out;
    out.reserve(1536);
    char hdr[160];
    std::snprintf(hdr, sizeof(hdr), "{\"ok\":true,\"totalMs\":%lld,\"nodes\":[", static_cast<long long>(totalMs));
    out += hdr;
    const size_t lim = std::min<size_t>(rows.size(), 25);
    for (size_t i = 0; i < lim; i++) {
        if (i > 0) out.push_back(',');
        int pct = totalMs > 0 ? static_cast<int>((rows[i].selfMs * 100) / totalMs) : 0;
        char rb[256];
        std::snprintf(rb, sizeof(rb), "{\"n\":\"%s\",\"k\":\"%s\",\"ms\":%lld,\"hits\":%lld,\"pct\":%d}",
                      json_escape(rows[i].name).c_str(),
                      json_escape(rows[i].kind).c_str(),
                      static_cast<long long>(rows[i].selfMs),
                      static_cast<long long>(rows[i].hits),
                      pct);
        out += rb;
    }
    out += "]}";
    return out;
}


// Level 11 Native Browser-Process, Memory Maps (VMA), JIT/RWX, Threads, FDs, I/O & System Snapshot
static bool contains_ci(const std::string& hay, const char* needle) {
    const size_t nlen = std::strlen(needle);
    if (nlen == 0 || hay.size() < nlen) return false;
    for (size_t i = 0; i + nlen <= hay.size(); i++) {
        size_t j = 0;
        while (j < nlen &&
               std::tolower(static_cast<unsigned char>(hay[i + j])) ==
               std::tolower(static_cast<unsigned char>(needle[j]))) {
            j++;
        }
        if (j == nlen) return true;
    }
    return false;
}

static std::string classify_vma_category(const std::string& path, bool is_rwx) {
    if (is_rwx || contains_ci(path, "jit-cache") || contains_ci(path, "jit_code")) {
        return "jit_code_rwx";
    }
    if (contains_ci(path, "libxul") || contains_ci(path, "libmozglue") ||
        contains_ci(path, "libnss3") || contains_ci(path, "liblgpllibs") ||
        contains_ci(path, "libsoftokn") || contains_ci(path, "libfreebl") ||
        contains_ci(path, "gecko")) {
        return "gecko_xul";
    }
    if (contains_ci(path, "webview") || contains_ci(path, "monochrome") ||
        contains_ci(path, "trichrome") || contains_ci(path, "chromium") ||
        contains_ci(path, "libv8")) {
        return "chromium_webview";
    }
    if (contains_ci(path, "libfable_fast") || contains_ci(path, "libfable_rust")) {
        return "fable_native";
    }
    if (contains_ci(path, "dalvik") || contains_ci(path, "art-heap")) {
        return "art_dalvik_heap";
    }
    if (contains_ci(path, "dmabuf") || contains_ci(path, "kgsl") ||
        contains_ci(path, "mali") || contains_ci(path, "adreno") ||
        contains_ci(path, "gralloc") || contains_ci(path, "libgles") ||
        contains_ci(path, "libegl") || contains_ci(path, "libvulkan") ||
        contains_ci(path, "swiftshader") || contains_ci(path, "goldfish") ||
        contains_ci(path, "gpu")) {
        return "gpu_graphics_dmabuf";
    }
    if (contains_ci(path, "scudo") || contains_ci(path, "jemalloc") ||
        contains_ci(path, "malloc") || path == "[heap]") {
        return "native_heap_malloc";
    }
    if (contains_ci(path, "ashmem") || contains_ci(path, "memfd") ||
        contains_ci(path, "/dev/shm")) {
        return "shared_ashmem";
    }
    if (contains_ci(path, "[stack") || contains_ci(path, "stack_and_tls")) {
        return "stack";
    }
    if (contains_ci(path, ".apk") || contains_ci(path, ".dex") ||
        contains_ci(path, ".vdex") || contains_ci(path, ".odex") ||
        contains_ci(path, ".oat") || contains_ci(path, ".art")) {
        return "dex_oat_apk";
    }
    if (contains_ci(path, ".ttf") || contains_ci(path, ".otf") ||
        contains_ci(path, "/fonts/")) {
        return "fonts";
    }
    if (!path.empty() && path[0] == '/') {
        return "system_libs";
    }
    return "anonymous_other";
}

static std::string read_level11_process_snapshot_impl() {
    std::string procName;
    int64_t pid = 0, ppid = 0, uid = 0, gid = 0;
    int64_t vmPeakKb = 0, vmSizeKb = 0, vmLckKb = 0, vmHwmKb = 0, vmRssKb = 0;
    int64_t rssAnonKb = 0, rssFileKb = 0, rssShmemKb = 0;
    int64_t vmDataKb = 0, vmStkKb = 0, vmExeKb = 0, vmLibKb = 0, vmPteKb = 0, vmSwapKb = 0;
    int64_t threads = 0, volCtx = 0, nonVolCtx = 0;

    if (FILE* f = std::fopen("/proc/self/status", "r")) {
        char line[384];
        while (std::fgets(line, sizeof(line), f)) {
            long long v = 0;
            if (std::strncmp(line, "Name:", 5) == 0) {
                const char* p = line + 5;
                while (*p == ' ' || *p == '\t') p++;
                procName.assign(p);
                while (!procName.empty() && (procName.back() == '\n' || procName.back() == '\r')) procName.pop_back();
            } else if (std::sscanf(line, "Pid: %lld", &v) == 1) pid = v;
            else if (std::sscanf(line, "PPid: %lld", &v) == 1) ppid = v;
            else if (std::sscanf(line, "Uid: %lld", &v) == 1) uid = v;
            else if (std::sscanf(line, "Gid: %lld", &v) == 1) gid = v;
            else if (std::sscanf(line, "VmPeak: %lld kB", &v) == 1) vmPeakKb = v;
            else if (std::sscanf(line, "VmSize: %lld kB", &v) == 1) vmSizeKb = v;
            else if (std::sscanf(line, "VmLck: %lld kB", &v) == 1) vmLckKb = v;
            else if (std::sscanf(line, "VmHWM: %lld kB", &v) == 1) vmHwmKb = v;
            else if (std::sscanf(line, "VmRSS: %lld kB", &v) == 1) vmRssKb = v;
            else if (std::sscanf(line, "RssAnon: %lld kB", &v) == 1) rssAnonKb = v;
            else if (std::sscanf(line, "RssFile: %lld kB", &v) == 1) rssFileKb = v;
            else if (std::sscanf(line, "RssShmem: %lld kB", &v) == 1) rssShmemKb = v;
            else if (std::sscanf(line, "VmData: %lld kB", &v) == 1) vmDataKb = v;
            else if (std::sscanf(line, "VmStk: %lld kB", &v) == 1) vmStkKb = v;
            else if (std::sscanf(line, "VmExe: %lld kB", &v) == 1) vmExeKb = v;
            else if (std::sscanf(line, "VmLib: %lld kB", &v) == 1) vmLibKb = v;
            else if (std::sscanf(line, "VmPTE: %lld kB", &v) == 1) vmPteKb = v;
            else if (std::sscanf(line, "VmSwap: %lld kB", &v) == 1) vmSwapKb = v;
            else if (std::sscanf(line, "Threads: %lld", &v) == 1) threads = v;
            else if (std::sscanf(line, "voluntary_ctxt_switches: %lld", &v) == 1) volCtx = v;
            else if (std::sscanf(line, "nonvoluntary_ctxt_switches: %lld", &v) == 1) nonVolCtx = v;
        }
        std::fclose(f);
    }

    int64_t smRss = 0, smPss = 0, smPssAnon = 0, smPssFile = 0, smPssShmem = 0;
    int64_t smShClean = 0, smShDirty = 0, smPrClean = 0, smPrDirty = 0;
    int64_t smRef = 0, smAnon = 0, smAnonHuge = 0, smSwap = 0, smSwapPss = 0, smLocked = 0;
    if (FILE* f = std::fopen("/proc/self/smaps_rollup", "r")) {
        char line[256];
        while (std::fgets(line, sizeof(line), f)) {
            long long v = 0;
            if (std::sscanf(line, "Rss: %lld kB", &v) == 1) smRss = v;
            else if (std::sscanf(line, "Pss: %lld kB", &v) == 1) smPss = v;
            else if (std::sscanf(line, "Pss_Anon: %lld kB", &v) == 1) smPssAnon = v;
            else if (std::sscanf(line, "Pss_File: %lld kB", &v) == 1) smPssFile = v;
            else if (std::sscanf(line, "Pss_Shmem: %lld kB", &v) == 1) smPssShmem = v;
            else if (std::sscanf(line, "Shared_Clean: %lld kB", &v) == 1) smShClean = v;
            else if (std::sscanf(line, "Shared_Dirty: %lld kB", &v) == 1) smShDirty = v;
            else if (std::sscanf(line, "Private_Clean: %lld kB", &v) == 1) smPrClean = v;
            else if (std::sscanf(line, "Private_Dirty: %lld kB", &v) == 1) smPrDirty = v;
            else if (std::sscanf(line, "Referenced: %lld kB", &v) == 1) smRef = v;
            else if (std::sscanf(line, "Anonymous: %lld kB", &v) == 1) smAnon = v;
            else if (std::sscanf(line, "AnonHugePages: %lld kB", &v) == 1) smAnonHuge = v;
            else if (std::sscanf(line, "Swap: %lld kB", &v) == 1) smSwap = v;
            else if (std::sscanf(line, "SwapPss: %lld kB", &v) == 1) smSwapPss = v;
            else if (std::sscanf(line, "Locked: %lld kB", &v) == 1) smLocked = v;
        }
        std::fclose(f);
    }

    int64_t utimeTicks = 0, stimeTicks = 0, minflt = 0, majflt = 0;
    if (FILE* f = std::fopen("/proc/self/stat", "r")) {
        char line[1024];
        if (std::fgets(line, sizeof(line), f)) {
            const char* rp = std::strrchr(line, ')');
            if (rp && rp[1] == ' ') {
                char st = 0;
                long long pp = 0, pg = 0, se = 0, ty = 0, tp = 0;
                unsigned long long fl = 0, mnf = 0, cmnf = 0, mjf = 0, cmjf = 0, ut = 0, stt = 0;
                if (std::sscanf(rp + 2, "%c %lld %lld %lld %lld %lld %llu %llu %llu %llu %llu %llu %llu",
                                &st, &pp, &pg, &se, &ty, &tp, &fl, &mnf, &cmnf, &mjf, &cmjf, &ut, &stt) >= 13) {
                    minflt = static_cast<int64_t>(mnf);
                    majflt = static_cast<int64_t>(mjf);
                    utimeTicks = static_cast<int64_t>(ut);
                    stimeTicks = static_cast<int64_t>(stt);
                }
            }
        }
        std::fclose(f);
    }

    long pageSize = sysconf(_SC_PAGESIZE);
    if (pageSize <= 0) pageSize = 4096;
    long clkTck = sysconf(_SC_CLK_TCK);
    if (clkTck <= 0) clkTck = 100;

    int64_t statmSize = 0, statmRes = 0, statmShared = 0, statmText = 0, statmData = 0;
    if (FILE* f = std::fopen("/proc/self/statm", "r")) {
        long long s0 = 0, s1 = 0, s2 = 0, s3 = 0, s4 = 0, s5 = 0;
        if (std::fscanf(f, "%lld %lld %lld %lld %lld %lld", &s0, &s1, &s2, &s3, &s4, &s5) >= 6) {
            statmSize = s0; statmRes = s1; statmShared = s2; statmText = s3; statmData = s5;
        }
        std::fclose(f);
    }

    int64_t ioRchar = -1, ioWchar = -1, ioSyscr = -1, ioSyscw = -1, ioReadB = -1, ioWriteB = -1;
    if (FILE* f = std::fopen("/proc/self/io", "r")) {
        char line[256];
        while (std::fgets(line, sizeof(line), f)) {
            long long v = 0;
            if (std::sscanf(line, "rchar: %lld", &v) == 1) ioRchar = v;
            else if (std::sscanf(line, "wchar: %lld", &v) == 1) ioWchar = v;
            else if (std::sscanf(line, "syscr: %lld", &v) == 1) ioSyscr = v;
            else if (std::sscanf(line, "syscw: %lld", &v) == 1) ioSyscw = v;
            else if (std::sscanf(line, "read_bytes: %lld", &v) == 1) ioReadB = v;
            else if (std::sscanf(line, "write_bytes: %lld", &v) == 1) ioWriteB = v;
        }
        std::fclose(f);
    }

    int64_t oomScore = -1, oomScoreAdj = -1001;
    if (FILE* f = std::fopen("/proc/self/oom_score", "r")) {
        long long v = 0;
        if (std::fscanf(f, "%lld", &v) == 1) oomScore = v;
        std::fclose(f);
    }
    if (FILE* f = std::fopen("/proc/self/oom_score_adj", "r")) {
        long long v = 0;
        if (std::fscanf(f, "%lld", &v) == 1) oomScoreAdj = v;
        std::fclose(f);
    }

    // Parse /proc/self/maps into category + module-level VMA summary (including RWX JIT regions)
    struct VmaCat {
        int64_t count = 0;
        int64_t kb = 0;
        int64_t rwxCount = 0;
        int64_t rwxKb = 0;
    };
    struct VmaPathAgg {
        std::string path;
        std::string category;
        int64_t regions = 0;
        int64_t totalKb = 0;
        int64_t rxKb = 0;
        int64_t rwKb = 0;
        int64_t rwxKb = 0;
        uint64_t lowAddr = ~uint64_t{0};
        uint64_t highAddr = 0;
    };
    std::unordered_map<std::string, VmaCat> vmaCats;
    std::unordered_map<std::string, VmaPathAgg> vmaPaths;
    int64_t totalVmaCount = 0, totalVmaKb = 0, totalRxKb = 0, totalRwKb = 0, totalRwxKb = 0, totalRwxCount = 0;
    int64_t anonVmaCount = 0, anonVmaKb = 0, fileVmaCount = 0, fileVmaKb = 0;

    if (FILE* f = std::fopen("/proc/self/maps", "r")) {
        char line[1024];
        while (std::fgets(line, sizeof(line), f)) {
            unsigned long long start = 0, end = 0, offset = 0, inode = 0;
            char perms[8] = {0};
            char dev[32] = {0};
            int consumed = 0;
            if (std::sscanf(line, "%llx-%llx %7s %llx %31s %llu%n",
                            &start, &end, perms, &offset, dev, &inode, &consumed) < 6) {
                continue;
            }
            if (end <= start) continue;
            int64_t kb = static_cast<int64_t>((end - start) >> 10);
            const char* pp = line + consumed;
            while (*pp == ' ' || *pp == '\t') pp++;
            std::string mpath(pp);
            while (!mpath.empty() && (mpath.back() == '\n' || mpath.back() == '\r')) mpath.pop_back();
            if (mpath.empty()) mpath = "[anon]";

            bool isR = perms[0] == 'r';
            bool isW = perms[1] == 'w';
            bool isX = perms[2] == 'x';
            bool isRwx = isW && isX;

            totalVmaCount++;
            totalVmaKb += kb;
            if (isR && isX && !isW) totalRxKb += kb;
            if (isR && isW && !isX) totalRwKb += kb;
            if (isRwx) { totalRwxCount++; totalRwxKb += kb; }
            if (mpath[0] == '/') { fileVmaCount++; fileVmaKb += kb; }
            else { anonVmaCount++; anonVmaKb += kb; }

            std::string cat = classify_vma_category(mpath, isRwx);
            auto& c = vmaCats[cat];
            c.count++;
            c.kb += kb;
            if (isRwx) { c.rwxCount++; c.rwxKb += kb; }

            if (vmaPaths.size() < 2048 || vmaPaths.find(mpath) != vmaPaths.end()) {
                auto& pa = vmaPaths[mpath];
                if (pa.path.empty()) { pa.path = mpath; pa.category = cat; }
                pa.regions++;
                pa.totalKb += kb;
                if (isR && isX && !isW) pa.rxKb += kb;
                if (isR && isW && !isX) pa.rwKb += kb;
                if (isRwx) pa.rwxKb += kb;
                if (start < pa.lowAddr) pa.lowAddr = start;
                if (end > pa.highAddr) pa.highAddr = end;
            }
        }
        std::fclose(f);
    }

    // Per-thread snapshot (/proc/self/task)
    struct ThreadRow {
        int64_t tid = 0;
        std::string comm;
        char state = '?';
        int64_t utime = 0;
        int64_t stime = 0;
    };
    std::vector<ThreadRow> threadRows;
    std::unordered_map<std::string, int> threadGroups;
    if (DIR* d = opendir("/proc/self/task")) {
        int scanned = 0;
        while (struct dirent* ent = readdir(d)) {
            if (ent->d_name[0] == '.' || scanned >= 256) continue;
            scanned++;
            ThreadRow tr;
            tr.tid = std::strtoll(ent->d_name, nullptr, 10);
            char path[320];
            std::snprintf(path, sizeof(path), "/proc/self/task/%s/comm", ent->d_name);
            if (FILE* tf = std::fopen(path, "r")) {
                char comm[80];
                if (std::fgets(comm, sizeof(comm), tf)) {
                    size_t len = std::strlen(comm);
                    while (len > 0 && (comm[len - 1] == '\n' || comm[len - 1] == '\r')) comm[--len] = '\0';
                    tr.comm.assign(comm, len);
                }
                std::fclose(tf);
            }
            std::snprintf(path, sizeof(path), "/proc/self/task/%s/stat", ent->d_name);
            if (FILE* sf = std::fopen(path, "r")) {
                char line[512];
                if (std::fgets(line, sizeof(line), sf)) {
                    const char* rp = std::strrchr(line, ')');
                    if (rp && rp[1] == ' ') {
                        char st = '?';
                        long long pp = 0, pg = 0, se = 0, ty = 0, tp = 0;
                        unsigned long long fl = 0, mnf = 0, cmnf = 0, mjf = 0, cmjf = 0, ut = 0, stt = 0;
                        if (std::sscanf(rp + 2, "%c %lld %lld %lld %lld %lld %llu %llu %llu %llu %llu %llu %llu",
                                        &st, &pp, &pg, &se, &ty, &tp, &fl, &mnf, &cmnf, &mjf, &cmjf, &ut, &stt) >= 13) {
                            tr.state = st;
                            tr.utime = static_cast<int64_t>(ut);
                            tr.stime = static_cast<int64_t>(stt);
                        }
                    }
                }
                std::fclose(sf);
            }
            if (!tr.comm.empty()) threadGroups[tr.comm]++;
            if (threadRows.size() < 160) threadRows.push_back(std::move(tr));
        }
        closedir(d);
    }

    // Open FD classifier (/proc/self/fd)
    int64_t fdCount = 0;
    std::unordered_map<std::string, int64_t> fdCats;
    std::vector<std::string> fdSamples;
    if (DIR* d = opendir("/proc/self/fd")) {
        char linkBuf[384];
        while (struct dirent* ent = readdir(d)) {
            if (ent->d_name[0] == '.') continue;
            fdCount++;
            if (fdCount <= 512) {
                char fpath[320];
                std::snprintf(fpath, sizeof(fpath), "/proc/self/fd/%s", ent->d_name);
                ssize_t n = readlink(fpath, linkBuf, sizeof(linkBuf) - 1);
                if (n > 0) {
                    linkBuf[n] = '\0';
                    std::string target(linkBuf, static_cast<size_t>(n));
                    std::string cat = "other";
                    if (target.rfind("socket:", 0) == 0) cat = "socket";
                    else if (target.rfind("pipe:", 0) == 0) cat = "pipe";
                    else if (contains_ci(target, "eventfd")) cat = "eventfd";
                    else if (contains_ci(target, "eventpoll")) cat = "epoll";
                    else if (contains_ci(target, "dmabuf")) cat = "dmabuf";
                    else if (contains_ci(target, "sync_file")) cat = "sync_file";
                    else if (contains_ci(target, "memfd") || contains_ci(target, "ashmem")) cat = "memfd_ashmem";
                    else if (contains_ci(target, "timerfd")) cat = "timerfd";
                    else if (!target.empty() && target[0] == '/') cat = "file";
                    fdCats[cat]++;
                    if (cat == "file" && fdSamples.size() < 32) fdSamples.push_back(target.size() > 320 ? target.substr(0, 320) : target);
                } else {
                    fdCats["unreadable"]++;
                }
            }
        }
        closedir(d);
    }

    // System /proc/meminfo & /proc/loadavg
    int64_t sysMemTotalKb = 0, sysMemFreeKb = 0, sysMemAvailKb = 0, sysBuffersKb = 0;
    int64_t sysCachedKb = 0, sysSwapTotalKb = 0, sysSwapFreeKb = 0, sysActiveKb = 0, sysInactiveKb = 0, sysDirtyKb = 0;
    if (FILE* f = std::fopen("/proc/meminfo", "r")) {
        char line[256];
        while (std::fgets(line, sizeof(line), f)) {
            long long v = 0;
            if (std::sscanf(line, "MemTotal: %lld kB", &v) == 1) sysMemTotalKb = v;
            else if (std::sscanf(line, "MemFree: %lld kB", &v) == 1) sysMemFreeKb = v;
            else if (std::sscanf(line, "MemAvailable: %lld kB", &v) == 1) sysMemAvailKb = v;
            else if (std::sscanf(line, "Buffers: %lld kB", &v) == 1) sysBuffersKb = v;
            else if (std::sscanf(line, "Cached: %lld kB", &v) == 1) sysCachedKb = v;
            else if (std::sscanf(line, "SwapTotal: %lld kB", &v) == 1) sysSwapTotalKb = v;
            else if (std::sscanf(line, "SwapFree: %lld kB", &v) == 1) sysSwapFreeKb = v;
            else if (std::sscanf(line, "Active: %lld kB", &v) == 1) sysActiveKb = v;
            else if (std::sscanf(line, "Inactive: %lld kB", &v) == 1) sysInactiveKb = v;
            else if (std::sscanf(line, "Dirty: %lld kB", &v) == 1) sysDirtyKb = v;
        }
        std::fclose(f);
    }

    double load1 = 0.0, load5 = 0.0, load15 = 0.0;
    if (FILE* f = std::fopen("/proc/loadavg", "r")) {
        if (std::fscanf(f, "%lf %lf %lf", &load1, &load5, &load15) < 3) { load1 = 0.0; load5 = 0.0; load15 = 0.0; }
        std::fclose(f);
    }

    // Sort category + path summaries
    std::vector<std::pair<std::string, VmaCat>> sortedCats(vmaCats.begin(), vmaCats.end());
    std::sort(sortedCats.begin(), sortedCats.end(), [](const auto& a, const auto& b) {
        return a.second.kb > b.second.kb;
    });

    std::vector<VmaPathAgg> sortedPaths;
    sortedPaths.reserve(vmaPaths.size());
    for (auto& kv : vmaPaths) sortedPaths.push_back(std::move(kv.second));
    std::sort(sortedPaths.begin(), sortedPaths.end(), [](const VmaPathAgg& a, const VmaPathAgg& b) {
        if (a.totalKb != b.totalKb) return a.totalKb > b.totalKb;
        return a.regions > b.regions;
    });

    std::sort(threadRows.begin(), threadRows.end(), [](const ThreadRow& a, const ThreadRow& b) {
        return (a.utime + a.stime) > (b.utime + b.stime);
    });

    std::vector<std::pair<std::string, int>> sortedGroups(threadGroups.begin(), threadGroups.end());
    std::sort(sortedGroups.begin(), sortedGroups.end(), [](const auto& a, const auto& b) {
        if (a.second != b.second) return a.second > b.second;
        return a.first < b.first;
    });

    std::string out;
    out.reserve(24576);
    char b[1024];
    std::snprintf(
        b, sizeof(b),
        "{\"ok\":true,\"level\":11,\"source\":\"cpp20-procfs\","
        "\"process\":{\"name\":\"%s\",\"pid\":%lld,\"ppid\":%lld,\"uid\":%lld,\"gid\":%lld,"
        "\"pageSizeBytes\":%ld,\"clkTck\":%ld,\"oomScore\":%lld,\"oomScoreAdj\":%lld,"
        "\"threads\":%lld,\"fdCount\":%lld,\"utimeTicks\":%lld,\"stimeTicks\":%lld,"
        "\"minflt\":%lld,\"majflt\":%lld,\"voluntaryCtxtSwitches\":%lld,\"nonvoluntaryCtxtSwitches\":%lld},",
        json_escape(procName).c_str(),
        static_cast<long long>(pid), static_cast<long long>(ppid),
        static_cast<long long>(uid), static_cast<long long>(gid),
        pageSize, clkTck,
        static_cast<long long>(oomScore), static_cast<long long>(oomScoreAdj),
        static_cast<long long>(threads), static_cast<long long>(fdCount),
        static_cast<long long>(utimeTicks), static_cast<long long>(stimeTicks),
        static_cast<long long>(minflt), static_cast<long long>(majflt),
        static_cast<long long>(volCtx), static_cast<long long>(nonVolCtx));
    out += b;

    std::snprintf(
        b, sizeof(b),
        "\"statusKb\":{\"vmPeak\":%lld,\"vmSize\":%lld,\"vmLck\":%lld,\"vmHwm\":%lld,\"vmRss\":%lld,"
        "\"rssAnon\":%lld,\"rssFile\":%lld,\"rssShmem\":%lld,\"vmData\":%lld,\"vmStk\":%lld,"
        "\"vmExe\":%lld,\"vmLib\":%lld,\"vmPte\":%lld,\"vmSwap\":%lld},"
        "\"smapsRollupKb\":{\"rss\":%lld,\"pss\":%lld,\"pssAnon\":%lld,\"pssFile\":%lld,\"pssShmem\":%lld,"
        "\"sharedClean\":%lld,\"sharedDirty\":%lld,\"privateClean\":%lld,\"privateDirty\":%lld,"
        "\"referenced\":%lld,\"anonymous\":%lld,\"anonHugePages\":%lld,\"swap\":%lld,\"swapPss\":%lld,\"locked\":%lld},"
        "\"statmPages\":{\"size\":%lld,\"resident\":%lld,\"shared\":%lld,\"text\":%lld,\"data\":%lld},"
        "\"io\":{\"rchar\":%lld,\"wchar\":%lld,\"syscr\":%lld,\"syscw\":%lld,\"readBytes\":%lld,\"writeBytes\":%lld},",
        static_cast<long long>(vmPeakKb), static_cast<long long>(vmSizeKb),
        static_cast<long long>(vmLckKb), static_cast<long long>(vmHwmKb), static_cast<long long>(vmRssKb),
        static_cast<long long>(rssAnonKb), static_cast<long long>(rssFileKb), static_cast<long long>(rssShmemKb),
        static_cast<long long>(vmDataKb), static_cast<long long>(vmStkKb),
        static_cast<long long>(vmExeKb), static_cast<long long>(vmLibKb),
        static_cast<long long>(vmPteKb), static_cast<long long>(vmSwapKb),
        static_cast<long long>(smRss), static_cast<long long>(smPss),
        static_cast<long long>(smPssAnon), static_cast<long long>(smPssFile), static_cast<long long>(smPssShmem),
        static_cast<long long>(smShClean), static_cast<long long>(smShDirty),
        static_cast<long long>(smPrClean), static_cast<long long>(smPrDirty),
        static_cast<long long>(smRef), static_cast<long long>(smAnon), static_cast<long long>(smAnonHuge),
        static_cast<long long>(smSwap), static_cast<long long>(smSwapPss), static_cast<long long>(smLocked),
        static_cast<long long>(statmSize), static_cast<long long>(statmRes),
        static_cast<long long>(statmShared), static_cast<long long>(statmText), static_cast<long long>(statmData),
        static_cast<long long>(ioRchar), static_cast<long long>(ioWchar),
        static_cast<long long>(ioSyscr), static_cast<long long>(ioSyscw),
        static_cast<long long>(ioReadB), static_cast<long long>(ioWriteB));
    out += b;

    std::snprintf(
        b, sizeof(b),
        "\"vmaSummary\":{\"totalRegions\":%lld,\"totalKb\":%lld,\"rxKb\":%lld,\"rwKb\":%lld,"
        "\"rwxRegions\":%lld,\"rwxKb\":%lld,\"anonRegions\":%lld,\"anonKb\":%lld,"
        "\"fileRegions\":%lld,\"fileKb\":%lld},\"vmaCategories\":[",
        static_cast<long long>(totalVmaCount), static_cast<long long>(totalVmaKb),
        static_cast<long long>(totalRxKb), static_cast<long long>(totalRwKb),
        static_cast<long long>(totalRwxCount), static_cast<long long>(totalRwxKb),
        static_cast<long long>(anonVmaCount), static_cast<long long>(anonVmaKb),
        static_cast<long long>(fileVmaCount), static_cast<long long>(fileVmaKb));
    out += b;

    for (size_t i = 0; i < sortedCats.size(); i++) {
        if (i > 0) out.push_back(',');
        std::snprintf(b, sizeof(b),
                      "{\"category\":\"%s\",\"regions\":%lld,\"kb\":%lld,\"rwxRegions\":%lld,\"rwxKb\":%lld}",
                      json_escape(sortedCats[i].first).c_str(),
                      static_cast<long long>(sortedCats[i].second.count),
                      static_cast<long long>(sortedCats[i].second.kb),
                      static_cast<long long>(sortedCats[i].second.rwxCount),
                      static_cast<long long>(sortedCats[i].second.rwxKb));
        out += b;
    }

    out += "],\"topMappings\":[";
    const size_t pLim = std::min<size_t>(sortedPaths.size(), 80);
    for (size_t i = 0; i < pLim; i++) {
        if (i > 0) out.push_back(',');
        const auto& m = sortedPaths[i];
        std::snprintf(
            b, sizeof(b),
            "{\"path\":\"%s\",\"category\":\"%s\",\"regions\":%lld,\"totalKb\":%lld,"
            "\"rxKb\":%lld,\"rwKb\":%lld,\"rwxKb\":%lld,\"low\":\"0x%llx\",\"high\":\"0x%llx\"}",
            json_escape(m.path.size() > 320 ? m.path.substr(0, 320) : m.path).c_str(), json_escape(m.category).c_str(),
            static_cast<long long>(m.regions), static_cast<long long>(m.totalKb),
            static_cast<long long>(m.rxKb), static_cast<long long>(m.rwKb), static_cast<long long>(m.rwxKb),
            static_cast<unsigned long long>(m.lowAddr), static_cast<unsigned long long>(m.highAddr));
        out += b;
    }

    out += "],\"threadGroups\":[";
    const size_t gLim = std::min<size_t>(sortedGroups.size(), 32);
    for (size_t i = 0; i < gLim; i++) {
        if (i > 0) out.push_back(',');
        std::snprintf(b, sizeof(b), "{\"name\":\"%s\",\"count\":%d}",
                      json_escape(sortedGroups[i].first).c_str(), sortedGroups[i].second);
        out += b;
    }

    out += "],\"topThreads\":[";
    const size_t tLim = std::min<size_t>(threadRows.size(), 80);
    for (size_t i = 0; i < tLim; i++) {
        if (i > 0) out.push_back(',');
        const auto& t = threadRows[i];
        std::snprintf(b, sizeof(b), "{\"tid\":%lld,\"comm\":\"%s\",\"state\":\"%c\",\"utime\":%lld,\"stime\":%lld}",
                      static_cast<long long>(t.tid), json_escape(t.comm).c_str(), t.state,
                      static_cast<long long>(t.utime), static_cast<long long>(t.stime));
        out += b;
    }

    out += "],\"fdCategories\":{";
    bool firstFd = true;
    for (const auto& kv : fdCats) {
        if (!firstFd) out.push_back(',');
        firstFd = false;
        std::snprintf(b, sizeof(b), "\"%s\":%lld", json_escape(kv.first).c_str(), static_cast<long long>(kv.second));
        out += b;
    }

    out += "},\"fdFileSamples\":[";
    for (size_t i = 0; i < fdSamples.size(); i++) {
        if (i > 0) out.push_back(',');
        out += "\"";
        out += json_escape(fdSamples[i]);
        out += "\"";
    }

    std::snprintf(
        b, sizeof(b),
        "],\"systemMemKb\":{\"memTotal\":%lld,\"memFree\":%lld,\"memAvailable\":%lld,\"buffers\":%lld,"
        "\"cached\":%lld,\"swapTotal\":%lld,\"swapFree\":%lld,\"active\":%lld,\"inactive\":%lld,\"dirty\":%lld},"
        "\"loadAvg\":[%.2f,%.2f,%.2f]}",
        static_cast<long long>(sysMemTotalKb), static_cast<long long>(sysMemFreeKb),
        static_cast<long long>(sysMemAvailKb), static_cast<long long>(sysBuffersKb),
        static_cast<long long>(sysCachedKb), static_cast<long long>(sysSwapTotalKb),
        static_cast<long long>(sysSwapFreeKb), static_cast<long long>(sysActiveKb),
        static_cast<long long>(sysInactiveKb), static_cast<long long>(sysDirtyKb),
        load1, load5, load15);
    out += b;
    return out;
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

JNIEXPORT jstring JNICALL
Java_com_fable_browser_engine_NativeDevToolsCore_nativeReadEngineDiagnostics(
    JNIEnv* env, jobject /*thiz*/) {
    std::string res = fable_devtools::read_engine_diagnostics_impl();
    return env->NewStringUTF(res.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_fable_browser_engine_NativeDevToolsCore_nativeAggregateFlameProfile(
    JNIEnv* env, jobject /*thiz*/, jstring jRawJson) {
    std::string res = fable_devtools::aggregate_flame_profile_impl(jstr_to_std(env, jRawJson));
    return env->NewStringUTF(res.c_str());
}

JNIEXPORT void JNICALL
Java_com_fable_browser_engine_NativeDevToolsCore_nativeClearHeapSnapshots(
    JNIEnv* /*env*/, jobject /*thiz*/) {
    fable_devtools::clear_snapshots_impl();
}


JNIEXPORT jstring JNICALL
Java_com_fable_browser_engine_NativeDevToolsCore_nativeReadLevel11ProcessSnapshot(
    JNIEnv* env, jobject /*thiz*/) {
    std::string res = fable_devtools::read_level11_process_snapshot_impl();
    return env->NewStringUTF(res.c_str());
}

} // extern "C"

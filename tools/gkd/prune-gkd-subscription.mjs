#!/usr/bin/env node
/**
 * 把 GKD 订阅（json5）精简成须须工具箱内置的开屏规则包。
 *
 * 用法：
 *   node tools/gkd/prune-gkd-subscription.mjs \
 *     --input <AIsouler_gkd.json5> \
 *     --out   app/src/main/assets/rules/gkd-splash.json
 *
 * 精简规则（2026-12-04 确定）：
 * 1. 只保留分类为「开屏广告」的规则组（全局组 + 各 App 的开屏组）；
 * 2. 归一化 GKD 的简写（rules 可以是字符串/数组）；
 * 3. 丢弃没有选择器的规则、依赖 preKeys 的规则、matchRoot 规则、非 clickNode/clickCenter 的动作；
 * 4. 同一 App 同一组内完全重复的规则去重；
 * 5. 去掉快照/示例 URL 等与运行无关的字段。
 */
import fs from 'node:fs';
import path from 'node:path';
import JSON5 from 'json5';

const args = process.argv.slice(2);
const get = (name, fallback) => {
  const i = args.indexOf('--' + name);
  return i >= 0 ? args[i + 1] : fallback;
};
const input = get('input');
const out = get('out');
if (!input || !out) {
  console.error('用法: node prune-gkd-subscription.mjs --input <xxx.json5> --out <gkd-splash.json>');
  process.exit(1);
}

const sub = JSON5.parse(fs.readFileSync(input, 'utf8'));
const isSplash = (name) => (name || '').startsWith('开屏广告');

const report = {
  source: { name: sub.name, version: sub.version },
  groups: 0,
  rules: 0,
  kept: 0,
  dropped: {},
  apps: 0,
  bytes: 0,
};
const drop = (k) => (report.dropped[k] = (report.dropped[k] || 0) + 1);

function normalizeRules(group) {
  const raw = group.rules;
  const list = [];
  const push = (x) => {
    if (x == null) return;
    if (typeof x === 'string') list.push({ matches: [x] });
    else if (Array.isArray(x)) list.push({ matches: x.map(String) });
    else list.push(x);
  };
  if (raw == null) return [];
  if (typeof raw === 'string' || !Array.isArray(raw)) push(raw);
  else raw.forEach(push);
  return list;
}

function hasIdentifyingAttr(rule) {
  const sels = [].concat(rule.matches || [], rule.anyMatches || [], rule.excludeMatches || [], rule.excludeAllMatches || []);
  return sels.some((sel) => /\[\s*[^\]]*\b(text|desc|id|vid|name)\b/.test(sel));
}

function asArray(v) {
  if (v === undefined || v === null) return undefined;
  if (Array.isArray(v)) return v.map(String);
  return [String(v)];
}

function cleanRule(rule) {
  const pick = {};
  for (const f of ['matches', 'anyMatches', 'excludeMatches', 'excludeAllMatches', 'activityIds', 'excludeActivityIds']) {
    const arr = asArray(rule[f]);
    if (arr !== undefined) pick[f] = arr;
  }
  for (const f of ['key', 'name', 'action', 'position', 'actionDelay', 'actionCd', 'actionMaximum', 'matchTime', 'resetMatch']) {
    if (rule[f] !== undefined && rule[f] !== null) pick[f] = rule[f];
  }
  return pick;
}

function cleanGroup(group) {
  const g = {};
  const fields = ['key', 'name', 'desc', 'actionDelay', 'actionCd', 'actionMaximum', 'matchTime', 'resetMatch', 'activityIds', 'excludeActivityIds'];
  for (const f of fields) if (group[f] !== undefined && group[f] !== null) g[f] = group[f];
  return g;
}

const globalGroups = [];
for (const g of sub.globalGroups || []) {
  if (!isSplash(g.name)) continue;
  report.groups++;
  const rules = [];
  const seen = new Set();
  for (const rawRule of normalizeRules(g)) {
    report.rules++;
    const r = cleanRule(rawRule);
    if (!(r.matches?.length || r.anyMatches?.length)) { drop('no_selector'); continue; }
    if (r.preKeys) { drop('pre_keys'); continue; }
    if (r.matchRoot) { drop('match_root'); continue; }
    if (r.action && !['clickNode', 'clickCenter', 'click'].includes(r.action)) { drop('action_' + r.action); continue; }
    const key = JSON.stringify([r.matches, r.anyMatches, r.excludeMatches, r.excludeAllMatches, r.activityIds]);
    if (seen.has(key)) { drop('duplicate'); continue; }
    seen.add(key);
    rules.push(r);
    report.kept++;
  }
  if (!rules.length) continue;
  const g2 = cleanGroup(g);
  g2.rules = rules;
  if (g.disableIfAppGroupMatch) g2.disableIfAppGroupMatch = g.disableIfAppGroupMatch;
  const excludePackages = (g.apps || []).filter((a) => a.enable === false).map((a) => a.id);
  if (excludePackages.length) g2.excludePackages = excludePackages;
  globalGroups.push(g2);
}

const apps = [];
for (const app of sub.apps || []) {
  const groups = [];
  for (const g of app.groups || []) {
    if (!isSplash(g.name)) continue;
    report.groups++;
    const rules = [];
    const seen = new Set();
    for (const rawRule of normalizeRules(g)) {
      report.rules++;
      const r = cleanRule(rawRule);
      if (!(r.matches?.length || r.anyMatches?.length)) { drop('no_selector'); continue; }
      if (r.preKeys) { drop('pre_keys'); continue; }
      if (r.matchRoot) { drop('match_root'); continue; }
      if (!hasIdentifyingAttr(r)) { drop('structural_only'); continue; }
      if (r.action && !['clickNode', 'clickCenter', 'click'].includes(r.action)) { drop('action_' + r.action); continue; }
      const key = JSON.stringify([r.matches, r.anyMatches, r.excludeMatches, r.excludeAllMatches, r.activityIds]);
      if (seen.has(key)) { drop('duplicate'); continue; }
      seen.add(key);
      rules.push(r);
      report.kept++;
    }
    if (!rules.length) continue;
    const g2 = cleanGroup(g);
    g2.rules = rules;
    groups.push(g2);
  }
  if (!groups.length) continue;
  report.apps++;
  apps.push({ pkg: app.id, name: app.name || null, groups });
}

const bundle = {
  format: 'xuxutoolbox-gkd-splash',
  formatVersion: 1,
  source: { name: sub.name, version: sub.version },
  generatedAt: new Date().toISOString(),
  globalGroups,
  apps,
};
const text = JSON.stringify(bundle);
fs.mkdirSync(path.dirname(out), { recursive: true });
fs.writeFileSync(out, text);
report.bytes = Buffer.byteLength(text);

const reportPath = 'docs/gkd-rule-pruning-report.json';
fs.writeFileSync(reportPath, JSON.stringify(report, null, 2));
console.log(JSON.stringify(report, null, 2));
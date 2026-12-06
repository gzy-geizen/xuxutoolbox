#!/usr/bin/env node
/**
 * 把 GKD 订阅（json5）精简成须须工具箱内置规则包。
 *
 * 用法：
 *   node tools/gkd/prune-gkd-subscription.mjs --profile splash --input <sub.json5> --out <gkd-splash.json>
 *   node tools/gkd/prune-gkd-subscription.mjs --profile inapp  --input <sub.json5> --out <gkd-inapp.json>
 *
 * profile=splash：只保留「开屏广告」类；要求选择器含 text/desc/id/vid/name，丢弃纯结构规则。
 * profile=inapp ：保留「局部广告 / 全屏广告 / 分段广告」类；保留结构规则；
 *                 丢弃引擎暂不支持的选择器（->、getChild/getPrev/getNext/getParent）与动作。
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
const profile = get('profile', 'splash');
if (!input || !out) {
  console.error('用法: node prune-gkd-subscription.mjs --profile <splash|inapp> --input <xxx.json5> --out <xxx.json>');
  process.exit(1);
}

const sub = JSON5.parse(fs.readFileSync(input, 'utf8'));
const categories = profile === 'inapp'
  ? ['局部广告', '全屏广告', '分段广告']
  : ['开屏广告'];
const keepStructural = profile === 'inapp';

function categoryOf(name) {
  return categories.find((c) => name === c || name.startsWith(c + '-')) || null;
}

const report = {
  profile,
  source: { name: sub.name, version: sub.version },
  categories,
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

const ALLOWED_POSITION_VARS = new Set([
  'left', 'top', 'right', 'bottom', 'width', 'height', 'screenWidth', 'screenHeight',
]);

function positionUnsupported(position) {
  if (!position) return null;
  for (const key of ['left', 'top', 'right', 'bottom', 'x', 'y']) {
    const expr = position[key];
    if (expr == null) continue;
    if (/\b(getChild|getPrev|getNext|getParent)\s*\(/.test(expr)) return 'position_function';
    const idents = [...String(expr).matchAll(/[A-Za-z_][A-Za-z0-9_]*/g)].map((m) => m[0]);
    if (idents.some((i) => !ALLOWED_POSITION_VARS.has(i))) return 'position_unsupported';
  }
  return null;
}

function hasAdjacentNodeParts(sel) {
  const tokens = sel.replace(/\[[^\]]*\]/g, ' ').split(/\s+/).filter(Boolean);
  let prevNode = false;
  for (const token of tokens) {
    if (/^[><+\-]/.test(token)) { prevNode = false; continue; }
    if (token.startsWith('@')) {
      if (prevNode) return true;
      prevNode = true;
      continue;
    }
    if (/^[A-Za-z_*]/.test(token)) {
      if (prevNode) return true;
      prevNode = true;
      continue;
    }
    prevNode = false;
  }
  return false;
}

function selectorUnsupported(sel) {
  if (/->/.test(sel)) return 'prev_relation';
  if (/\b(getChild|getPrev|getNext|getParent)\s*\(/.test(sel)) return 'node_function';
  if (/\b(prev|next)\b/.test(sel) || /\.(div|times|rem)\s*\(/.test(sel)) return 'node_expr';
  if (hasAdjacentNodeParts(sel)) return 'adjacent_nodes';
  if (/\]\s+(?![\[<>+\-])[@A-Za-z_*]/.test(sel)) return 'adjacent_nodes';
  return null;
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
  const fields = ['key', 'name', 'desc', 'actionDelay', 'actionCd', 'actionMaximum', 'matchTime', 'resetMatch'];
  for (const f of fields) if (group[f] !== undefined && group[f] !== null) g[f] = group[f];
  for (const f of ['activityIds', 'excludeActivityIds']) {
    const arr = asArray(group[f]);
    if (arr !== undefined) g[f] = arr;
  }
  return g;
}

function acceptRule(rawRule) {
  report.rules++;
  const r = cleanRule(rawRule);
  if (!(r.matches?.length || r.anyMatches?.length)) { drop('no_selector'); return null; }
  if (rawRule.preKeys != null) { drop('pre_keys'); return null; }
  if (rawRule.matchRoot === true) { drop('match_root'); return null; }
  if (rawRule.enable === false) { drop('disabled_rule'); return null; }
  if (r.action && !['clickNode', 'clickCenter', 'click'].includes(r.action)) { drop('action_' + r.action); return null; }
  if (!keepStructural && !hasIdentifyingAttr(r)) { drop('structural_only'); return null; }
  if (keepStructural) {
    if (rawRule.position != null) { drop('position_action'); return null; }
    const sels = [].concat(r.matches || [], r.anyMatches || [], r.excludeMatches || [], r.excludeAllMatches || []);
    for (const s of sels) {
      const u = selectorUnsupported(s);
      if (u) { drop(u); return null; }
    }
    const pu = positionUnsupported(r.position);
    if (pu) { drop(pu); return null; }
  }
  return r;
}

const globalGroups = [];
if (profile !== 'inapp') {
  for (const g of sub.globalGroups || []) {
    if (!categoryOf(g.name)) continue;
    if (g.enable === false) { drop('disabled_group'); continue; }
    report.groups++;
    const rules = [];
    const seen = new Set();
    for (const rawRule of normalizeRules(g)) {
      const r = acceptRule(rawRule);
      if (!r) continue;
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
}

const apps = [];
for (const app of sub.apps || []) {
  const groups = [];
  for (const g of app.groups || []) {
    const category = categoryOf(g.name);
    if (!category) continue;
    if (g.enable === false) { drop('disabled_group'); continue; }
    report.groups++;
    const rules = [];
    const seen = new Set();
    for (const rawRule of normalizeRules(g)) {
      const r = acceptRule(rawRule);
      if (!r) continue;
      const key = JSON.stringify([r.matches, r.anyMatches, r.excludeMatches, r.excludeAllMatches, r.activityIds]);
      if (seen.has(key)) { drop('duplicate'); continue; }
      seen.add(key);
      rules.push(r);
      report.kept++;
    }
    if (!rules.length) continue;
    const g2 = cleanGroup(g);
    g2.category = category;
    g2.rules = rules;
    groups.push(g2);
  }
  if (!groups.length) continue;
  report.apps++;
  apps.push({ pkg: app.id, name: app.name || null, groups });
}

// 手工兜底：腾讯视频暂停广告常见「可点击容器 > 非 clickable 的关闭广告文案」，
// 原订阅只有「文案节点自身 clickable」的规则；这里补一条无 activityIds 的低风险规则。
const QQLIVE_PAUSE_DESCENDANT = {
  key: 21,
  name: '暂停广告-容器后代关闭文案',
  category: '全屏广告',
  matches: ['@[clickable=true] <<n [text^="关闭广告"]'],
  action: 'clickNode',
};
const MANUAL_QQLIVE_PAUSE_RULE = {
  key: 20,
  name: '暂停广告-容器>关闭文案',
  category: '全屏广告',
  matches: ['@[clickable=true] > [text^="关闭广告"]'],
  action: 'clickNode',
};
if (profile === 'inapp') {
  const qqlive = apps.find((app) => app.pkg === 'com.tencent.qqlive');
  const group = qqlive?.groups.find((g) => g.name === '全屏广告-视频播放时的广告');
  if (group && !group.rules.some((r) => r.key === MANUAL_QQLIVE_PAUSE_RULE.key)) {
    group.rules.push(MANUAL_QQLIVE_PAUSE_RULE);
    group.rules.push(QQLIVE_PAUSE_DESCENDANT);
    report.kept += 2;
  }
}

const bundle = {
  format: profile === 'inapp' ? 'xuxutoolbox-gkd-inapp' : 'xuxutoolbox-gkd-splash',
  formatVersion: 1,
  profile,
  source: { name: sub.name, version: sub.version },
  generatedAt: new Date().toISOString(),
  globalGroups,
  apps,
};
const text = JSON.stringify(bundle);
fs.mkdirSync(path.dirname(out), { recursive: true });
fs.writeFileSync(out, text);
report.bytes = Buffer.byteLength(text);

const reportPath = 'docs/gkd-rule-pruning-report-' + profile + '.json';
fs.writeFileSync(reportPath, JSON.stringify(report, null, 2));
console.log(JSON.stringify(report, null, 2));

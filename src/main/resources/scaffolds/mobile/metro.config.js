// The workspace root keeps the web app's React 18 (its package.json pins it); this app's React 19
// is in its own node_modules. Every package, those hoisted to the root included, resolves from
// here first, so the app and React Native share one React.
const path = require('path');
const { getDefaultConfig } = require('expo/metro-config');

const config = getDefaultConfig(__dirname);
config.resolver.disableHierarchicalLookup = true;
config.resolver.nodeModulesPaths = [
  path.resolve(__dirname, 'node_modules'),
  path.resolve(__dirname, '../../node_modules'),
];

module.exports = config;

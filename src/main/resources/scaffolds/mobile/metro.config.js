// The web and mobile apps share one React 19, hoisted to the workspace root (its package.json pins
// it). Every package resolves from this app's node_modules first, then the root's, so a package
// the app pins at another version than the web app still wins here.
const path = require('path');
const { getDefaultConfig } = require('expo/metro-config');

const config = getDefaultConfig(__dirname);
config.resolver.disableHierarchicalLookup = true;
config.resolver.nodeModulesPaths = [
  path.resolve(__dirname, 'node_modules'),
  path.resolve(__dirname, '../../node_modules'),
];

module.exports = config;

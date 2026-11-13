'use strict';
const divisions = require('./data/divisions.js');
const { createAddressParserEngine } = require('./engine.js');
module.exports = createAddressParserEngine(divisions);

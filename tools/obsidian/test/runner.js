'use strict';

const assert = require('node:assert/strict');

const tests = [];

function test(name, fn) {
  tests.push({ name, fn });
}

async function run() {
  let pass = 0;
  let fail = 0;
  for (const item of tests) {
    try {
      await item.fn();
      pass++;
      console.log('PASS ' + item.name);
    } catch (err) {
      fail++;
      console.log('FAIL ' + item.name);
      console.log(String((err && err.stack) || err).replace(/^/gm, '    '));
    }
  }
  console.log(pass + ' passed, ' + fail + ' failed');
  return fail === 0;
}

module.exports = { test, run, assert };

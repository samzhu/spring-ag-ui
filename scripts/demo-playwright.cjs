const assert = require('node:assert/strict');
const path = require('node:path');
const { chromium } = require(path.resolve('build/playwright/node_modules/playwright'));

const baseUrl = process.env.DEMO_URL || 'http://127.0.0.1:18080/';
const defaultPrompt = '請用簡短文字介紹 AG-UI 的事件串流。';
const expectedTypes = [
  'RUN_STARTED', 'TEXT_MESSAGE_START', 'TEXT_MESSAGE_CONTENT', 'TEXT_MESSAGE_CONTENT',
  'TEXT_MESSAGE_CONTENT', 'TEXT_MESSAGE_END', 'RUN_FINISHED'
];

async function until(predicate, description, timeout = 10000) {
  const deadline = Date.now() + timeout;
  while (Date.now() < deadline) {
    const value = await predicate();
    if (value) return value;
    await new Promise(resolve => setTimeout(resolve, 40));
  }
  throw new Error(`等待逾時：${description}`);
}

async function eventTypes(page) {
  return page.locator('.event-name').allTextContents();
}

async function waitForTypes(page, expected) {
  await until(async () => JSON.stringify(await eventTypes(page)) === JSON.stringify(expected), expected.join(', '));
}

async function main() {
  const browser = await chromium.launch({ headless: true });
  try {
  const context = await browser.newContext({ viewport: { width: 1366, height: 1000 } });
  await context.addInitScript(() => {
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText: async () => { throw new Error('clipboard denied by browser test'); } }
    });
  });
  const page = await context.newPage();
  const requests = [];
  page.on('request', request => {
    if (request.url().endsWith('/agent') && request.method() === 'POST') requests.push(request.postDataJSON());
  });
  await page.goto(baseUrl);
  for (let index = 0; index < expectedTypes.length; index++) {
    await until(async () => {
      const visibleTypes = await eventTypes(page);
      return visibleTypes.length >= index + 1
        && JSON.stringify(visibleTypes.slice(0, index + 1)) === JSON.stringify(expectedTypes.slice(0, index + 1));
    }, `逐幀收到 ${expectedTypes[index]}`);
  }
  assert.equal(requests.length, 1);
  assert.equal(requests[0].messages[0].content, defaultPrompt);
  const deltas = await page.locator('.event-row.type-TEXT_MESSAGE_CONTENT .event-preview').allTextContents();
  assert.deepEqual(deltas, [
    'RUN_STARTED 表示這次執行已開始。',
    '你正在讀的回覆分成三段，每段都由一個 TEXT_MESSAGE_CONTENT 事件送達。',
    '展開時間線上的事件，就能看到 delta 裡的文字。最後的 RUN_FINISHED 表示執行完成。'
  ]);
  for (let index = 0; index < expectedTypes.length; index++) {
    await until(async () => (await eventTypes(page))[index] === expectedTypes[index], `event ${index + 1}`);
  }
  const firstDelta = page.locator('.event-row.type-TEXT_MESSAGE_CONTENT').first().locator('details');
  assert.match(await firstDelta.locator('pre').innerText(), /"delta": "RUN_STARTED 表示這次執行已開始。"/);
  await page.screenshot({ path: 'build/previews/desktop.png', fullPage: true });
  await page.setViewportSize({ width: 390, height: 844 });
  await page.screenshot({ path: 'build/previews/mobile.png', fullPage: true });
  await page.setViewportSize({ width: 1366, height: 1000 });
  await firstDelta.getByRole('button', { name: '複製事件 JSON' }).click();
  await until(() => page.locator('#manualCopy').isVisible(), '複製事件 JSON 的手動備援');
  assert.match(await page.locator('#manualCopyText').inputValue(), /"type":\s*"TEXT_MESSAGE_CONTENT"/);

  const prompt = page.getByLabel('訊息');
  await page.getByRole('button', { name: '複製 RunAgentInput JSON' }).click();
  await until(() => page.locator('#manualCopy').isVisible(), '複製請求的手動備援');
  assert.deepEqual(JSON.parse(await page.locator('#manualCopyText').inputValue()), requests[0]);

  await prompt.fill('草稿 🚀 保留');
  await page.getByRole('button', { name: '清空對話與事件' }).click();
  assert.equal(await prompt.inputValue(), '草稿 🚀 保留');
  assert.equal(await page.getByRole('button', { name: '複製 RunAgentInput JSON' }).isDisabled(), true);
  const countBeforeIme = requests.length;
  await prompt.evaluate(element => {
    element.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true, isComposing: true }));
    element.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true, keyCode: 229, which: 229 }));
  });
  await new Promise(resolve => setTimeout(resolve, 100));
  assert.equal(requests.length, countBeforeIme, 'IME confirming Enter does not submit');
  assert.equal(await prompt.inputValue(), '草稿 🚀 保留');

  await prompt.fill('自訂問題：請解釋 🚀 與事件順序');
  await page.getByRole('button', { name: '送出訊息' }).click();
  await waitForTypes(page, expectedTypes);
  assert.equal(requests.at(-1).messages[0].content, '自訂問題：請解釋 🚀 與事件順序');
  assert.match(await page.locator('.message.assistant').last().innerText(), /你提到「自訂問題：請解釋 🚀 與事件順序」。/);

  await page.getByLabel('示範情境').selectOption('slow');
  await prompt.fill('慢速串流');
  await page.getByRole('button', { name: '送出訊息' }).click();
  await until(async () => (await eventTypes(page)).length >= 2, '慢速串流開始');
  await page.getByRole('button', { name: '停止' }).click();
  assert.equal(await page.locator('#runStatus').innerText(), '已停止');
  assert.equal(await page.getByRole('button', { name: '停止' }).isVisible(), false);

  await page.getByLabel('示範情境').selectOption('text');
  await prompt.fill('停止後重跑');
  await page.getByRole('button', { name: '送出訊息' }).click();
  await waitForTypes(page, expectedTypes);
  assert.equal(await page.locator('#runStatus').innerText(), '已完成');

  await page.getByLabel('示範情境').selectOption('error');
  await prompt.fill('錯誤情境');
  await page.getByRole('button', { name: '送出訊息' }).click();
  await waitForTypes(page, ['RUN_STARTED', 'RUN_ERROR']);
  assert.equal(await page.locator('#runStatus').innerText(), '發生錯誤');
  assert.equal(await page.getByRole('button', { name: '停止' }).isVisible(), false);

  await page.setViewportSize({ width: 390, height: 844 });
  await page.getByLabel('示範情境').selectOption('text');
  await prompt.fill('手機寬度檢查');
  await page.getByRole('button', { name: '送出訊息' }).click();
  await waitForTypes(page, expectedTypes);
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true, '390px viewport has no horizontal overflow');
  console.log(`Playwright passed: ${requests.length} POSTs, ${expectedTypes.length} ordered events, desktop 1366px, mobile 390px`);
  } finally {
    await browser.close();
  }
}

main().catch(error => {
  console.error(error);
  process.exitCode = 1;
});

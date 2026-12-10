import assert from 'node:assert/strict'
import { fileURLToPath } from 'node:url'
import { readFileSync } from 'node:fs'
import { chromium, request } from '../frontend/node_modules/playwright/index.mjs'

const baseURL = process.env.WEB_URL ?? 'http://127.0.0.1:5173'
const password = process.env.DEMO_PASSWORD
assert(password, 'DEMO_PASSWORD is required')

async function json(response) {
  assert(response.ok(), `HTTP ${response.status()} at ${response.url()}: ${await response.text()}`)
  return response.json()
}

async function authenticate(role) {
  const context = await request.newContext({ baseURL })
  const { token } = await json(await context.get('/api/v1/auth/csrf'))
  const { accessToken } = await json(await context.post('/api/v1/auth/login', {
    data: { email: role + '@claimiq.test', password },
    headers: { 'X-XSRF-TOKEN': token },
  }))
  return { context, headers: { Authorization: 'Bearer ' + accessToken } }
}

const customer = await authenticate('customer')
const officer = await authenticate('claims_officer')
let browser
try {
  const { id: policyId } = await json(await customer.context.post('/api/v1/policies', {
    headers: customer.headers, data: { productId: '10000000-0000-0000-0000-000000000001' },
  }))
  const { id } = await json(await customer.context.post('/api/v1/claims', {
    headers: customer.headers,
    data: { policyId, amount: 12000, description: 'Synthetic fraud-display verification', incidentOn: new Date().toISOString().slice(0, 10) },
  }))
  const claim = '/api/v1/claims/' + id
  await json(await customer.context.post(claim + '/documents', {
    headers: customer.headers,
    multipart: { kind: 'Medical invoice', file: { name: 'hospital-demo.png', mimeType: 'image/png', buffer: readFileSync(fileURLToPath(new URL('../datasets/invoices/hospital-demo.png', import.meta.url))) } },
  }))
  await json(await customer.context.post(claim + '/submit', { headers: customer.headers }))
  let assessment
  for (let attempt = 0; attempt < 45 && !assessment; attempt++) {
    const state = await json(await officer.context.get(claim + '/assessment', { headers: officer.headers }))
    if (state.payload) assessment = JSON.parse(state.payload)
    else await new Promise(resolve => setTimeout(resolve, 500))
  }
  assert.equal(assessment?.model_version, 'synthetic-study-v2')
  assert.equal(assessment.factors.length, 4)

  browser = await chromium.launch({ args: ['--disable-gpu', '--renderer-process-limit=1'] })
  const page = await browser.newPage({ baseURL })
  await page.goto('/login')
  await page.getByLabel('Email address').fill('claims_officer@claimiq.test')
  await page.getByLabel('Password').fill(password)
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  await page.waitForURL('**/workspace')
  await page.goto('/workspace/claims/' + id)
  const panel = page.locator('section').filter({ has: page.getByRole('heading', { name: 'Fraud assessment' }) })
  await panel.getByText(`${assessment.score} / 100`, { exact: true }).waitFor()
  await panel.getByText(assessment.model_version, { exact: true }).waitFor()
  for (const factor of assessment.factors) {
    await panel.getByText(factor.log_odds_contribution.toFixed(3), { exact: true }).first().waitFor()
  }
  await page.screenshot({ path: 'docs/fraud-study/frontend-fraud-assessment.png', fullPage: true })
  await browser.close()
  browser = undefined
  const reason = 'Confirm the date on this synthetic invoice.'
  await json(await officer.context.post(claim + '/request-information', { headers: officer.headers, data: { reason } }))
  const pending = await json(await customer.context.get(claim, { headers: customer.headers }))
  assert.equal(pending.status, 'ADDITIONAL_INFORMATION_REQUIRED')
  await json(await customer.context.post(claim + '/submit', { headers: customer.headers }))
  let reviewable = false
  for (let attempt = 0; attempt < 45; attempt++) {
    const updated = await json(await officer.context.get(claim, { headers: officer.headers }))
    if (updated.status === 'UNDER_REVIEW') {
      reviewable = true
      break
    }
    await new Promise(resolve => setTimeout(resolve, 500))
  }
  assert(reviewable, 'Resubmitted low-risk fixture should return to officer review')
  const decision = await json(await officer.context.post(claim + '/decision', {
    headers: officer.headers, data: { status: 'REJECTED', amount: 0, reason: 'Synthetic manual review' },
  }))
  assert.equal(decision.status, 'REJECTED')
  console.log('Chromium score and four contributions, information request, resubmission and manual rejection passed.')
} finally {
  await browser?.close()
  await customer.context.dispose()
  await officer.context.dispose()
}

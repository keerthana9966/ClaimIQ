import { defineConfig } from '@playwright/test'
export default defineConfig({
  testDir:'./e2e', timeout:90000, workers:1,
  use:{baseURL:process.env.WEB_URL??'http://127.0.0.1:5173',
    launchOptions:process.env.CHROMIUM_PATH?{executablePath:process.env.CHROMIUM_PATH,args:['--no-sandbox']}:{}},
  reporter:[['list'],['json',{outputFile:'test-results/report.json'}]],
})

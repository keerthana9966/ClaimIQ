import { afterEach, describe, expect, it, vi } from 'vitest'
import { api, setSession, write } from './api'

afterEach(()=>{vi.unstubAllGlobals();setSession(null)})

describe('API client',()=>{
  it('sets bearer authorization for a protected request',async()=>{
    setSession({accessToken:'fixture',role:'CUSTOMER',name:'Test',id:'fixture'})
    const fetch=vi.fn().mockResolvedValue(new Response('{"role":"CUSTOMER"}'))
    vi.stubGlobal('fetch',fetch)
    await expect(api('/auth/me')).resolves.toEqual({role:'CUSTOMER'})
    expect(fetch.mock.calls[0][1].headers.get('Authorization')).toBe('Bearer fixture')
  })

  it('requests and sends a CSRF token for sign-in',async()=>{
    const fetch=vi.fn().mockResolvedValueOnce(new Response('{"token":"csrf-fixture"}'))
      .mockResolvedValueOnce(new Response('{"accessToken":"fixture"}'))
    vi.stubGlobal('fetch',fetch)
    await write('/auth/login',{email:'demo@example.test',password:'test-password'})
    expect(fetch.mock.calls[0][0]).toBe('/api/v1/auth/csrf')
    expect(fetch.mock.calls[1][1].headers.get('X-XSRF-TOKEN')).toBe('csrf-fixture')
  })

  it('surfaces API errors',async()=>{
    vi.stubGlobal('fetch',vi.fn().mockResolvedValue(new Response('{"detail":"Claim not found"}',{status:404})))
    await expect(api('/claims/unknown')).rejects.toThrow('Claim not found')
  })
})

import { BlockList, isIP, isIPv6 } from 'net'

// LAN, this machine, and Tailscale (100.64.0.0/10, fd7a:…). Everything else counts as the internet.
const PRIVATE = new BlockList()
PRIVATE.addSubnet('127.0.0.0', 8, 'ipv4')
PRIVATE.addSubnet('10.0.0.0', 8, 'ipv4')
PRIVATE.addSubnet('172.16.0.0', 12, 'ipv4')
PRIVATE.addSubnet('192.168.0.0', 16, 'ipv4')
PRIVATE.addSubnet('100.64.0.0', 10, 'ipv4')
PRIVATE.addAddress('::1', 'ipv6')
PRIVATE.addSubnet('fc00::', 7, 'ipv6')
PRIVATE.addSubnet('fe80::', 10, 'ipv6')

export const isPrivateAddress = (ip) => !!ip && !!isIP(ip) && PRIVATE.check(ip, isIPv6(ip) ? 'ipv6' : 'ipv4')

// A site on the internet can point its own domain at this server (DNS rebinding), and the browser
// then treats the page as that site's. So the name in the request must be one no public DNS can
// claim: a private IP literal, a bare name, or a name under .local or .ts.net.
// ponytail: any other private DNS name just gets the key prompt; add an allowlist if one is ever used.
export function isLocalHostHeader(header) {
  if (!header) return false
  try {
    const host = new URL(`http://${header}`).hostname.replace(/^\[|\]$/g, '')
    return isPrivateAddress(host) || !/[.:]/.test(host) || /\.(local|ts\.net)$/.test(host)
  } catch {
    return false
  }
}

// What a fetch on the owner's behalf must not reach, on top of the above. A list of its own, because
// PRIVATE also decides who gets the API key.
const NOT_PUBLIC = new BlockList()
NOT_PUBLIC.addSubnet('169.254.0.0', 16, 'ipv4') // link-local
NOT_PUBLIC.addSubnet('0.0.0.0', 8, 'ipv4')      // "this host"
NOT_PUBLIC.addSubnet('224.0.0.0', 3, 'ipv4')    // multicast and reserved
NOT_PUBLIC.addAddress('::', 'ipv6')
NOT_PUBLIC.addSubnet('64:ff9b::', 96, 'ipv6')   // NAT64, which wraps any IPv4 address
NOT_PUBLIC.addSubnet('ff00::', 8, 'ipv6')       // multicast
NOT_PUBLIC.addSubnet('192.0.0.0', 24, 'ipv4')   // protocol assignments
NOT_PUBLIC.addSubnet('198.18.0.0', 15, 'ipv4')  // benchmarking
NOT_PUBLIC.addSubnet('::', 96, 'ipv6')          // IPv4-compatible
NOT_PUBLIC.addSubnet('::ffff:0:0:0', 96, 'ipv6') // IPv4-translated, not the mapped ::ffff:0:0/96
NOT_PUBLIC.addSubnet('2002::', 16, 'ipv6')      // 6to4, which wraps any IPv4 address
NOT_PUBLIC.addSubnet('64:ff9b:1::', 48, 'ipv6') // local NAT64
NOT_PUBLIC.addSubnet('fec0::', 10, 'ipv6')      // site-local

export const isPublicAddress = (ip) =>
  !!ip && !!isIP(ip) && !isPrivateAddress(ip) && !NOT_PUBLIC.check(ip, isIPv6(ip) ? 'ipv6' : 'ipv4')

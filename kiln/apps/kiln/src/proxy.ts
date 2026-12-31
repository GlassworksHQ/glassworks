import { NextResponse, type NextRequest } from 'next/server';
import { handleBetaRequest } from './beta/proxy';

export async function proxy(request: NextRequest) {
  // Never proxy from inside a beta preview build itself.
  if (process.env.NEXT_PUBLIC_KILN_BETA) return NextResponse.next();
  return handleBetaRequest(request);
}

export const config = {
  matcher: ['/beta', '/beta/:path*'],
};

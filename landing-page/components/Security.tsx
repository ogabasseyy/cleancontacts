
import React from 'react';

export const Security: React.FC = () => {
  return (
    <section id="security" className="py-20 border-t border-white/5 bg-[#080808] scroll-mt-32" aria-labelledby="security-heading">
      <div className="container mx-auto px-6 text-center">
        <div className="max-w-3xl mx-auto mb-12">
          <div className="w-16 h-16 bg-white/5 rounded-2xl mx-auto flex items-center justify-center mb-6">
             <svg className="w-8 h-8 text-brand" fill="none" viewBox="0 0 24 24" stroke="currentColor" aria-hidden="true" focusable="false"><path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M12 15v2m-6 4h12a2 2 0 002-2v-6a2 2 0 00-2-2H6a2 2 0 00-2 2v6a2 2 0 002 2zm10-10V7a4 4 0 00-8 0v4h8z" /></svg>
          </div>
          <h2 id="security-heading" className="text-3xl font-bold mb-4">On-Device by Default. Transparent When Linked.</h2>
          <p className="text-gray-400">
            Standard contact scanning, duplicate detection, and junk or format cleaning run 100% on-device without uploading your contacts — while optional WhatsApp Cloud tools stay encrypted and strictly opt-in.
          </p>
        </div>

        <ul className="grid md:grid-cols-3 gap-8 text-left list-none p-0 m-0">
          <li className="p-6 rounded-2xl bg-white/5 border border-white/5 hover:bg-white/10 hover:-translate-y-1 transition-all duration-300">
            <h3 className="text-lg font-semibold text-white mb-2">100% On-Device Core Cleaning</h3>
            <p className="text-sm text-gray-400">Standard scanning, duplicate detection, junk removal, and E.164 formatting happen locally on your phone without uploading your address book.</p>
          </li>
          <li className="p-6 rounded-2xl bg-white/5 border border-white/5 hover:bg-white/10 hover:-translate-y-1 transition-all duration-300">
             <h3 className="text-lg font-semibold text-white mb-2">Opt-In Encrypted WhatsApp Cloud</h3>
             <p className="text-sm text-gray-400">Optional WhatsApp Cloud linking &amp; USync number verification transmit session metadata and phone numbers over encrypted HTTPS to api.contactscleaner.tech — never sold or shared, and deleted when you unlink.</p>
          </li>
          <li className="p-6 rounded-2xl bg-white/5 border border-white/5 hover:bg-white/10 hover:-translate-y-1 transition-all duration-300">
             <h3 className="text-lg font-semibold text-white mb-2">Preview-First &amp; 1-Tap Undo</h3>
             <p className="text-sm text-gray-400">Review every change before confirming, with local 1-tap Undo snapshots for Trash, Name Upgrades, Secondary Number Pruning, and Duplicate Linking.</p>
          </li>
        </ul>
      </div>
    </section>
  );
};

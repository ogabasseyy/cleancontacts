
import React from 'react';

export const SupportCard: React.FC = () => {
  return (
    <div className="glass-panel backdrop-blur-xl rounded-3xl p-8 md:p-12 shadow-2xl animate-in fade-in zoom-in duration-300">
      <title>Support - Contacts Cleaner</title>
      <meta name="description" content="Get help with Contacts Cleaner. Find answers to common questions, report issues, or contact our support team." />
      <link rel="canonical" href="https://contactscleaner.tech/support" />
       <div className="text-center mb-12">
          <div className="inline-flex items-center justify-center w-16 h-16 rounded-2xl bg-brand/20 text-brand mb-6">
             <svg className="w-8 h-8" fill="none" viewBox="0 0 24 24" stroke="currentColor" aria-hidden="true" focusable="false"><path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M18.364 5.636l-3.536 3.536m0 5.656l3.536 3.536M9.172 9.172L5.636 5.636m3.536 9.192l-3.536 3.536M21 12a9 9 0 11-18 0 9 9 0 0118 0zm-5 0a4 4 0 11-8 0 4 4 0 018 0z" /></svg>
          </div>
          <h1 className="text-4xl md:text-5xl font-extrabold mb-4 bg-clip-text text-transparent bg-gradient-to-b from-white to-gray-500">
            How can we help?
          </h1>
          <p className="text-xl text-gray-400">Search our knowledge base or get in touch.</p>
       </div>

       <ul className="grid gap-6 mb-12 list-none p-0 m-0">
          <li className="p-6 rounded-2xl bg-white/5 border border-white/5 hover:border-brand/30 transition-colors">
             <h3 className="text-lg font-bold text-white mb-2">How does the duplicate detection work?</h3>
             <p className="text-gray-400 leading-relaxed">Our AI uses a fuzzy matching algorithm that looks at names, phone numbers, and emails. It assigns a similarity score to potential matches. Pairs with a score above 82% are flagged as duplicates for your review.</p>
          </li>
          
          <li className="p-6 rounded-2xl bg-white/5 border border-white/5 hover:border-brand/30 transition-colors">
             <h3 className="text-lg font-bold text-white mb-2">Is my data safe?</h3>
             <p className="text-gray-400 leading-relaxed">Yes. Standard contact scanning, duplicate detection, and junk/format cleaning run 100% on-device without uploading your contacts. If you opt in to WhatsApp Cloud linking or number verification, linked WhatsApp session metadata and phone numbers (for USync registration checks) are transmitted over encrypted HTTPS to api.contactscleaner.tech with no contact-list resale or third-party sharing, and sessions/caches are deleted when you unlink.</p>
          </li>

          <li className="p-6 rounded-2xl bg-white/5 border border-white/5 hover:border-brand/30 transition-colors">
             <h3 className="text-lg font-bold text-white mb-2">Can I undo changes?</h3>
             <p className="text-gray-400 leading-relaxed">Every write uses preview-first confirmation, and destructive or rename actions — Trash, Name Upgrades, Secondary Number Pruning, and Duplicate Linking — create local snapshots you can undo in 1 tap from the History tab within 30 days.</p>
          </li>
       </ul>

       <div className="p-8 rounded-2xl bg-brand/5 border border-brand/10 text-center">
          <h3 className="text-2xl font-bold text-white mb-4">Still need help?</h3>
          <p className="text-gray-400 mb-8 max-w-lg mx-auto">Our support team is available Monday through Friday to assist with any issues you might encounter.</p>
          
          <a 
            href="mailto:support@contactscleaner.tech" 
            className="inline-flex items-center gap-2 px-8 py-4 rounded-full bg-brand text-black hover:bg-white transition-colors font-bold text-lg shadow-lg shadow-brand/20 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-brand focus-visible:ring-offset-2 focus-visible:ring-offset-dark"
          >
            <svg className="w-5 h-5" fill="none" viewBox="0 0 24 24" stroke="currentColor" aria-hidden="true" focusable="false"><path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M3 8l7.89 5.26a2 2 0 002.22 0L21 8M5 19h14a2 2 0 002-2V7a2 2 0 00-2-2H5a2 2 0 00-2 2v10a2 2 0 002 2z" /></svg>
            Contact Support
          </a>
       </div>
    </div>
  );
};

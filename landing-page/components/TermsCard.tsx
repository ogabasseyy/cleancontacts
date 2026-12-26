
import React from 'react';

export const TermsCard: React.FC = () => {
  return (
    <div className="glass-panel backdrop-blur-xl rounded-3xl p-8 md:p-12 shadow-2xl animate-in fade-in zoom-in duration-300">
      <title>Terms of Service - Contacts Cleaner</title>
      <meta name="description" content="Terms of Service for Contacts Cleaner. Review the terms and conditions for using our AI-powered contact management app." />
      <link rel="canonical" href="https://contactscleaner.tech/terms" />
      <div className="prose prose-invert max-w-none prose-headings:font-bold prose-p:text-gray-400 prose-strong:text-brand prose-a:text-brand">
        
        <div className="flex items-center gap-2 mb-8">
           <span className="h-1 w-12 bg-brand rounded-full"></span>
           <span className="text-xs font-mono text-brand tracking-widest uppercase">Last Updated: December 2026</span>
        </div>

        <h1 className="text-4xl md:text-5xl font-extrabold mb-8 bg-clip-text text-transparent bg-gradient-to-b from-white to-gray-500">
          Terms of Service
        </h1>

        <section className="mb-12">
          <h2 className="text-2xl font-bold text-white mb-4">1. Acceptance of Terms</h2>
          <p className="leading-relaxed mb-4">
            By accessing and using <strong className="text-white">Contacts Cleaner</strong>, you accept and agree to be bound by the terms and provision of this agreement. In addition, when using this app's particular services, you shall be subject to any posted guidelines or rules applicable to such services.
          </p>
        </section>

        <section className="mb-12">
          <h2 className="text-2xl font-bold text-white mb-4">2. License to Use</h2>
          <p className="leading-relaxed mb-4">
             Contacts Cleaner grants you a revocable, non-exclusive, non-transferable, limited license to download, install and use the Application strictly in accordance with the terms of this Agreement.
          </p>
          <ul className="list-disc pl-5 text-gray-400 space-y-2">
             <li>You may not decompile, reverse engineer, disassemble, attempt to derive the source code of, or decrypt the Application.</li>
             <li>You may not use the Application for any revenue generating endeavor, commercial enterprise, or other purpose for which it is not designed or intended.</li>
          </ul>
        </section>

        <section className="mb-12">
          <h2 className="text-2xl font-bold text-white mb-4">3. User Data &amp; Privacy</h2>
          <p className="leading-relaxed">
            We respect your privacy. As detailed in our Privacy Policy, standard contact scanning, duplicate detection, and junk or phone-format cleaning run <strong className="text-white">100% locally on your device</strong> without uploading your address book. Network transmission occurs only when you explicitly initiate optional features such as WhatsApp Cloud session linking or number verification via <code className="text-brand">api.contactscleaner.tech</code>. We never sell, rent, or share your contact data with third parties. By using our Service, you agree to the data practices described in our Privacy Policy.
          </p>
        </section>

        <section className="mb-12">
          <h2 className="text-2xl font-bold text-white mb-4">4. Subscriptions &amp; Billing</h2>
          <p className="leading-relaxed mb-4">
            Premium features of Contacts Cleaner are offered through an <strong className="text-white">auto-renewing Monthly subscription</strong> or a <strong className="text-white">one-time Lifetime purchase</strong>.
          </p>
          <p className="leading-relaxed">
            Monthly subscriptions are billed in advance on a recurring monthly cycle and automatically renew unless cancelled at least 24 hours before the end of the current billing period. Your Apple App Store or Google Play account will be charged for renewal within 24 hours prior to the end of the current period, and you can manage or cancel your subscription at any time in your App Store or Google Play account settings. The Lifetime option is a single one-time purchase with no recurring charges.
          </p>
        </section>

        <section className="mb-12">
          <h2 className="text-2xl font-bold text-white mb-4">5. Limitation of Liability</h2>
          <p className="leading-relaxed">
            In no event shall Contacts Cleaner, nor its directors, employees, partners, agents, suppliers, or affiliates, be liable for any indirect, incidental, special, consequential or punitive damages, including without limitation, loss of profits, data, use, goodwill, or other intangible losses, resulting from your access to or use of or inability to access or use the Service.
          </p>
        </section>

        <section className="mt-16 pt-12 border-t border-white/10">
          <h2 className="text-2xl font-bold text-white mb-6">Contact Us</h2>
          <p className="mb-6">
            If you have any questions about these Terms, please contact us.
          </p>
          <a 
            href="mailto:legal@contactscleaner.tech" 
            className="inline-flex items-center gap-3 px-6 py-3 rounded-full bg-brand/10 border border-brand/30 text-brand hover:bg-brand/20 transition-all font-semibold no-underline focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-brand focus-visible:ring-offset-2 focus-visible:ring-offset-dark"
          >
            <svg className="h-5 w-5" fill="none" viewBox="0 0 24 24" stroke="currentColor" aria-hidden="true" focusable="false">
              <path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M3 8l7.89 5.26a2 2 0 002.22 0L21 8M5 19h14a2 2 0 002-2V7a2 2 0 00-2-2H5a2 2 0 00-2 2v10a2 2 0 002 2z" />
            </svg>
            legal@contactscleaner.tech
          </a>
        </section>
      </div>
    </div>
  );
};

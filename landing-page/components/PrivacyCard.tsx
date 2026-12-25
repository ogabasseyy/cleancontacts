
import React from 'react';

export const PrivacyCard: React.FC = () => {
  return (
    <div className="glass-panel backdrop-blur-xl rounded-3xl p-8 md:p-12 shadow-2xl animate-in fade-in zoom-in duration-300">
      <title>Privacy Policy - Contacts Cleaner</title>
      <meta name="description" content="Privacy Policy for Contacts Cleaner. Standard contact scanning and cleaning run 100% on-device, with encrypted opt-in WhatsApp Cloud verification." />
      <link rel="canonical" href="https://contactscleaner.tech/privacy" />
      <div className="prose prose-invert max-w-none prose-headings:font-bold prose-p:text-gray-400 prose-strong:text-brand prose-a:text-brand">
        
        <div className="flex items-center gap-2 mb-8">
           <span className="h-1 w-12 bg-brand rounded-full"></span>
           <span className="text-xs font-mono text-brand tracking-widest uppercase">Effective Date: October 2023 • Updated: December 2026</span>
        </div>

        <h1 className="text-4xl md:text-5xl font-extrabold mb-8 bg-clip-text text-transparent bg-gradient-to-b from-white to-gray-500">
          Privacy Policy
        </h1>

        <section className="mb-12">
          <h2 className="text-2xl font-bold text-white mb-4 flex items-center gap-3">
            1. Introduction
          </h2>
          <p className="leading-relaxed mb-4">
            Welcome to <strong className="text-white">Contacts Cleaner</strong>. Your privacy is paramount to our mission. This Privacy Policy describes how your personal information is processed when you install or use our mobile application.
          </p>
          <p className="leading-relaxed">
            Standard contact scanning, duplicate detection, and junk or phone-format cleaning run <strong className="text-white">100% on-device</strong> without uploading your contacts. Network transmission occurs only when you explicitly initiate optional features such as WhatsApp Cloud linking or number verification.
          </p>
        </section>

        <section className="mb-12">
          <h2 className="text-2xl font-bold text-white mb-4 flex items-center gap-3">
            2. Information We Process
          </h2>
          <ul className="grid md:grid-cols-2 gap-6 not-prose list-none p-0 m-0">
            <li className="bg-black/40 border border-white/5 p-5 rounded-2xl">
              <h3 className="text-brand font-semibold mb-3">On-Device Contact Data</h3>
              <p className="text-sm text-gray-400">
                We request permission to access your device&apos;s contact list locally to identify duplicates, junk entries, formatting issues, and sensitive data shields without uploading your address book.
              </p>
            </li>
            <li className="bg-black/40 border border-white/5 p-5 rounded-2xl">
              <h3 className="text-brand font-semibold mb-3">Optional WhatsApp Cloud Verification</h3>
              <p className="text-sm text-gray-400">
                Only when you voluntarily link WhatsApp Cloud or run user-initiated number verification, linked WhatsApp session metadata and phone numbers (for USync registration checks) are sent over encrypted HTTPS to <code className="text-brand">api.contactscleaner.tech</code>.
              </p>
            </li>
            <li className="bg-black/40 border border-white/5 p-5 rounded-2xl md:col-span-2">
              <h3 className="text-brand font-semibold mb-3">Device &amp; Purchase Diagnostics</h3>
              <p className="text-sm text-gray-400">
                Minimal technical metadata such as app version, OS version, and subscription entitlement status (via Apple App Store / Google Play / RevenueCat) is used to deliver purchases and maintain app reliability.
              </p>
            </li>
          </ul>
        </section>

        <section className="mb-12">
          <h2 className="text-2xl font-bold text-white mb-4 flex items-center gap-3">
            3. How We Use Data
          </h2>
          <ul className="space-y-4 list-none p-0 not-prose">
            {[
              "Scanning, detecting, and linking or consolidating duplicate contacts locally on your device.",
              "Removing empty, placeholder, or invalid junk contact entries and standardizing E.164 phone formats on-device.",
              "Maintaining local Undo history snapshots on your device for reversible actions.",
              "Performing optional, user-initiated WhatsApp Cloud session sync and USync phone-number registration verification via api.contactscleaner.tech.",
              "Exporting vCard (.vcf) or CSV (.csv) backups directly to destinations you choose."
            ].map((item, idx) => (
              <li key={idx} className="flex items-start gap-3 text-gray-400">
                <svg className="h-5 w-5 text-brand mt-0.5 shrink-0" fill="none" viewBox="0 0 24 24" stroke="currentColor" aria-hidden="true" focusable="false">
                  <path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2.5} d="M5 13l4 4L19 7" />
                </svg>
                <span>{item}</span>
              </li>
            ))}
          </ul>
        </section>

        <section className="mb-12">
          <h2 className="text-2xl font-bold text-white mb-4 flex items-center gap-3">
            4. Data Security, Retention &amp; No Third-Party Sharing
          </h2>
          <p className="leading-relaxed mb-4">
            Standard contact scanning, duplicate detection, and junk/format cleaning run <strong className="text-white">100% locally on your device</strong> without uploading your contacts.
          </p>
          <p className="leading-relaxed">
            When you opt in to WhatsApp Cloud linking or number verification, your linked WhatsApp session metadata and phone numbers checked via USync are transmitted over encrypted HTTPS to <code className="text-brand">api.contactscleaner.tech</code> solely to return your WhatsApp contact and business-profile insights. <strong className="text-white">We never sell, rent, or share your contact lists or phone numbers with third parties or advertisers</strong>, and your linked WhatsApp session and server/local caches are deleted when you unlink.
          </p>
        </section>

        <section className="mb-12">
          <h2 className="text-2xl font-bold text-white mb-4 flex items-center gap-3">
            5. Your Rights
          </h2>
          <p className="leading-relaxed mb-6">
            Under GDPR and CCPA, you have the right to:
          </p>
          <ol className="space-y-3 not-prose list-none p-0">
            <li className="flex gap-4 p-4 rounded-xl border border-white/5 hover:border-brand/50 transition-colors bg-white/5">
              <span className="text-brand font-mono font-bold" aria-hidden="true">01</span>
              <div>
                <h4 className="text-white font-medium">Access & Portability</h4>
                <p className="text-xs text-gray-400">Request a copy of the data we process about you.</p>
              </div>
            </li>
            <li className="flex gap-4 p-4 rounded-xl border border-white/5 hover:border-brand/50 transition-colors bg-white/5">
              <span className="text-brand font-mono font-bold" aria-hidden="true">02</span>
              <div>
                <h4 className="text-white font-medium">Erasure</h4>
                <p className="text-xs text-gray-400">Request the deletion of your account and associated data.</p>
              </div>
            </li>
            <li className="flex gap-4 p-4 rounded-xl border border-white/5 hover:border-brand/50 transition-colors bg-white/5">
              <span className="text-brand font-mono font-bold" aria-hidden="true">03</span>
              <div>
                <h4 className="text-white font-medium">Opt-Out</h4>
                <p className="text-xs text-gray-400">Revoke contact permissions at any time via device settings.</p>
              </div>
            </li>
          </ol>
        </section>

        <section className="mt-16 pt-12 border-t border-white/10">
          <h2 className="text-2xl font-bold text-white mb-6">Contact Us</h2>
          <p className="mb-6">
            If you have any questions about this Privacy Policy, please contact our Cyber-Security team at:
          </p>
          <a 
            href="mailto:privacy@contactscleaner.tech" 
            className="inline-flex items-center gap-3 px-6 py-3 rounded-full bg-brand/10 border border-brand/30 text-brand hover:bg-brand/20 transition-all font-semibold no-underline focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-brand focus-visible:ring-offset-2 focus-visible:ring-offset-dark"
          >
            <svg className="h-5 w-5" fill="none" viewBox="0 0 24 24" stroke="currentColor" aria-hidden="true" focusable="false">
              <path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M3 8l7.89 5.26a2 2 0 002.22 0L21 8M5 19h14a2 2 0 002-2V7a2 2 0 00-2-2H5a2 2 0 00-2 2v10a2 2 0 002 2z" />
            </svg>
            privacy@contactscleaner.tech
          </a>
        </section>
      </div>
    </div>
  );
};

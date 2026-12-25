import React, { useState } from 'react';

const faqs = [
  {
    question: "How does Contacts Cleaner find duplicate contacts?",
    answer: "Contacts Cleaner uses AI and fuzzy matching with an 82% similarity threshold to analyze names, phone numbers, and email addresses. It detects exact duplicates, near-duplicates, and similar contacts across Google, iCloud, and device accounts — even when they have slight variations or misspellings."
  },
  {
    question: "Can Contacts Cleaner save unsaved WhatsApp chats and replace placeholder names?",
    answer: "Yes. When you link WhatsApp Cloud, Contacts Cleaner previews unsaved chat threads and raw number-only contacts (+234 / +1) before saving real WhatsApp profile or verified business names (with optional .vcf/.csv preview export). For existing contacts, you can review side-by-side diffs to upgrade generic placeholders like 'Customer 2', 'IG Tailor', or 'Dispatch' — with 1-tap Undo for name upgrades."
  },
  {
    question: "How do WhatsApp Business enrichment, Smart Labels, and Secondary Number Cleanup work?",
    answer: "With preview-first confirmation, the WhatsApp Cloud Suite populates missing Company, Category, Business Email, Website URL, and Street Address fields (plus Bio on Android) from verified WhatsApp Business profiles without overwriting existing user data, and organizes business contacts into searchable Google or Device Contact Groups (such as 'WhatsApp • Retail' or 'WhatsApp • Logistics'). You can also opt in to prune secondary numbers not registered on WhatsApp (while keeping office landlines and active SIMs) with 1-tap Undo."
  },
  {
    question: "Is Contacts Cleaner safe for my contacts?",
    answer: "Yes. Standard contact scanning, duplicate detection, and junk/format cleaning run 100% on-device without uploading your contacts. Optional, user-initiated WhatsApp Cloud linking and number verification transmit your linked WhatsApp session metadata and phone numbers (for USync registration checks) over encrypted HTTPS to api.contactscleaner.tech with no permanent contact-list resale or third-party sharing, and sessions/caches are deleted when you unlink. Sensitive IDs (SSNs, BVNs, PINs), shortcodes, and email-only contacts are shielded from bulk purges."
  },
  {
    question: "Does it work with iCloud and Google Contacts?",
    answer: "Yes. Contacts Cleaner merges and consolidates duplicates across Google, iCloud, and device accounts intelligently, and syncs saved WhatsApp names and Smart Business Category Labels directly into your primary editable account."
  },
  {
    question: "How is this different from iPhone's or Android's built-in duplicate detection?",
    answer: "Built-in contact apps only catch basic exact matches. Contacts Cleaner combines 82%-similarity fuzzy duplicate matching, 12-category junk detection, international E.164 number formatting, sensitive PII protection, and the full WhatsApp Cloud Suite across 50,000+ contacts."
  },
  {
    question: "What types of junk contacts does it detect?",
    answer: "Contacts Cleaner identifies 12 types of junk including missing names, contacts without phone numbers, emoji-only names, symbol-only names, numerical names, stylized Unicode fonts, repetitive digits, invalid characters, and suspicious placeholder lines."
  },
  {
    question: "Can I undo changes made by Contacts Cleaner?",
    answer: "Contacts Cleaner combines preview-first confirmation for every write (including additive actions like saving new WhatsApp contacts, Business Profile Enrichment, and Smart Category Labels) with 1-tap Undo snapshots in History for destructive and rename actions: Trash, Name Upgrades, Secondary Number Pruning, and Duplicate Linking."
  }
];

export const FAQ: React.FC = () => {
  const [openIndex, setOpenIndex] = useState<number | null>(null);

  const toggle = (index: number) => {
    setOpenIndex(openIndex === index ? null : index);
  };

  return (
    <section id="faq" className="py-20 bg-dark relative scroll-mt-32" aria-labelledby="faq-heading">
      <div className="container mx-auto px-6 max-w-3xl">
        <div className="mb-12 text-center">
          <h2 id="faq-heading" className="text-3xl md:text-5xl font-bold mb-6">Frequently Asked Questions</h2>
          <p className="text-gray-400">Everything you need to know about cleaning, enriching, and organizing your contacts.</p>
        </div>

        <div className="space-y-3">
          {faqs.map((faq, index) => (
            <div
              key={faq.question}
              className="glass-panel rounded-2xl overflow-hidden transition-all duration-300"
            >
              <h3 className="m-0 p-0 text-base md:text-lg font-semibold text-white w-full">
                <button
                  type="button"
                  id={`faq-question-${index}`}
                  onClick={() => toggle(index)}
                  className="w-full flex items-center justify-between p-6 text-left gap-4 hover:bg-white/5 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-brand transition-colors"
                  aria-expanded={openIndex === index}
                  aria-controls={`faq-answer-${index}`}
                >
                  <span>{faq.question}</span>
                  <svg
                    className={`w-5 h-5 text-brand shrink-0 transition-transform duration-300 ${openIndex === index ? 'rotate-180' : ''}`}
                    fill="none"
                    viewBox="0 0 24 24"
                    stroke="currentColor"
                    aria-hidden="true"
                    focusable="false"
                  >
                    <path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M19 9l-7 7-7-7" />
                  </svg>
                </button>
              </h3>
              <div
                id={`faq-answer-${index}`}
                role="region"
                aria-labelledby={`faq-question-${index}`}
                aria-hidden={openIndex !== index}
                className={`overflow-hidden transition-all duration-300 ${openIndex === index ? 'max-h-96 opacity-100' : 'max-h-0 opacity-0'}`}
              >
                <p className="px-6 pb-6 text-gray-400 leading-relaxed">{faq.answer}</p>
              </div>
            </div>
          ))}
        </div>
      </div>
    </section>
  );
};

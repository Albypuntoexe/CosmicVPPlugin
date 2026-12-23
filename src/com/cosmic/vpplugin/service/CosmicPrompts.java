package com.cosmic.vpplugin.service;

/**
 * Prompt del metodo CosMet (De Vito et al.) e prompt v7.0 per il modello locale (gpt-oss 20B).
 *
 * <h3>Provenienza</h3>
 * {@link #SYSTEM_SPLIT_UC} e {@link #SYSTEM_COSMIC_MEASURE} sono generati automaticamente da {@code prompt.py} del professore tramite uno
 * script che estrae le costanti con {@code ast.literal_eval}: i testi sono IDENTICI carattere per carattere all'originale Python (i
 * caratteri non-ASCII, es. le virgolette tipografiche, sono scritti come escape unicode). NON vanno modificati a mano: se il professore
 * aggiorna prompt.py, rigenerare quelle due costanti. Restano nel file come riferimento (Step 1 / Step 2 del metodo CosMet).
 *
 * <h3>Prompt v7.0 realmente usati dalla pipeline</h3>
 * <ul>
 *   <li>v8.0 (G-1): il prompt di SEGMENTAZIONE in piu' processi funzionali (Step 1b della v7.0) e' stato RIMOSSO. Uno use case e' UN
 *       processo funzionale ([CosMet] par. 4.3, ground truth: nessuno use case diviso in piu' FP).</li>
 *   <li>{@link #SYSTEM_MICRO_MEASURE_V7} (Step 2, una frase per chiamata): procedura decisionale numerata per un modello da 20B, con
 *       regole esplicite per click, form vuote, righe "Include" e messaggi. Sostituisce l'invio dei few-shot del professore, il cui
 *       quarto esempio ("Search for ships") metteva sei triggering event in un solo processo.</li>
 * </ul>
 *
 * Mapping con functions.py (metodo originale):
 *   split_sentences()  ->  SYSTEM_SPLIT_UC  +  {@link #userSplit(String)}                (Step 1)
 *   cosmic_analyze()   ->  SYSTEM_COSMIC_MEASURE (+ addendum JSON) + {@link #userMeasure} (Step 2; nella v7.0 non e' piu' inviato: resta per provenienza)
 */
public final class CosmicPrompts {

    private CosmicPrompts() { }

    // ---------------------------------------------------------------- STEP 1 (Sentence Splitter)

    public static final String SYSTEM_SPLIT_UC =
            "split all the following sentences, numbering the new sentences so that each new sentence is grammatically correct.\n" +
            "\n" +
            "Example 1:\n" +
            "\n" +
            "MAIN SCENARIO:\n" +
            "- The system validates the given date interval: the start date must be greater than or equal to today's date, and the end date must be greater than or equal to the start date. Moreover, the system verifies that the room type is not null and the number of adults is greater than 0. If the number of children is greater than 0, it checks if their ages have been specified.\n" +
            "- The system searches for the season configuration in the given interval. The system stores the reservation header containing the ID, date interval, reservation date, status, number of adults, number of children, fiscal code, total amount, and \"special requests.\" The status of the new reservation is \"Reserved.\".  In addition, the system stores the booked room(s) for the given date interval, then saves the requested services for the selected room(s) and the children's ages.\n" +
            "- The system searches for and lists the data.\n" +
            "\n" +
            "Split:\n" +
            "MAIN SCENARIO:\n" +
            "1. The system validates the given date interval.\n" +
            "2. The start date must be greater than or equal to today's date.\n" +
            "3. The end date must be greater than or equal to the start date.\n" +
            "4. The system verifies that the room type is not null.\n" +
            "5. The number of adults must be greater than 0.\n" +
            "6. If the number of children is greater than 0, it checks if their ages have been specified.\n" +
            "7. The system searches for the season configuration in the given interval.\n" +
            "8. The system stores the reservation header containing various information.\n" +
            "9. The status of the new reservation is \"Reserved\".\n" +
            "10. The system stores the booked room(s) for the given date interval.\n" +
            "11. The system saves the requested services for the selected room(s).\n" +
            "12. The system saves the children's ages.\n" +
            "13. The system searches for the data.\n" +
            "14. The system lists the data.\n" +
            "\n" +
            "###\n" +
            "\n" +
            "Example 2:\n" +
            "\n" +
            "MAIN SCENARIO:\n" +
            "- C-Reg validates the data to ensure the proper formats and checks whether a Professor of that ID\n" +
            "already exists. If the entered data are valid, C-Reg creates a record for the new Professor.\n" +
            "- The system checks that: the surname and name fields contain at least two characters, the fiscal code field is valid, the date of birth is correct, the email address is valid and records the new customer in persistent storage.\n" +
            "\n" +
            "Alternative flow no. 1:\n" +
            "2.a1. if data entered is not valid, C-Reg displays one or more error messages, for example:\n" +
            "'Professor ID unknown', Professor name already exists', \"Professor Data Invalid\". The Registrar\n" +
            "can then change or correct the data.\n" +
            "2.a2. The flow of events resumes at step 2 of the MAIN SCENARIO.\n" +
            "\n" +
            "Alternative flow no. 2:\n" +
            "2.b1. if data entered is not valid, C-Reg displays one or more error messages, for example:\n" +
            "'Professor ID unknown', Professor name already exists', \"Professor Data Invalid\". The Registrar\n" +
            "can cancel the operation.\n" +
            "2.b2. The flow of events ends.\n" +
            "\n" +
            "Exceptions:\n" +
            "- The system shows an error message stating that the provided data are not valid. The flow of events ends.\n" +
            "\n" +
            "Split:\n" +
            "MAIN SCENARIO:\n" +
            "1. C-Reg validates the data to ensure proper formats.\n" +
            "2. C-Reg checks if a Professor with the same ID already exists.\n" +
            "3. If the entered data is valid, C-Reg creates a record for the new Professor.\n" +
            "4. The system checks that the surname and name fields contain at least two characters.\n" +
            "5. The system checks that the fiscal code field is valid.\n" +
            "6. The system checks that the date of birth is correct.\n" +
            "7. The system checks that the email address is valid.\n" +
            "8. The system records the new customer in persistent storage.\n" +
            "\n" +
            "Alternative flow no. 1:\n" +
            "2.a1. if data entered is not valid, C-Reg displays one or more error messages, for example:\n" +
            "'Professor ID unknown', Professor name already exists', \"Professor Data Invalid\".\n" +
            "2.a2. The Registrar can then change or correct the data.\n" +
            "2.a3. The flow of events resumes at step 2 of the MAIN SCENARIO.\n" +
            "\n" +
            "Alternative flow no. 2:\n" +
            "2.b1. if data entered is not valid, C-Reg displays one or more error messages, for example:\n" +
            "'Professor ID unknown', Professor name already exists', \"Professor Data Invalid\".\n" +
            "2.b2. The Registrar can cancel the operation. \n" +
            "2.b3. The flow of events ends.\n" +
            "\n" +
            "Exceptions:\n" +
            "9. The system shows an error message stating that the provided data are not valid. \n" +
            "10. The flow of events ends.\n" +
            "\n" +
            "###\n" +
            "\n" +
            "Example 3:\n" +
            "\n" +
            "MAIN SCENARIO:\n" +
            "1. The system requests the Sensor to change its status, sending the 'turn on/off' signal.\n" +
            "2. The system requests the Sensor to remove the data, sending the 'Remove data' command.\n" +
            "3.  The system updates the Reservation details and the Boked room , setting the reservation status to 'accepted' and the room attributes as follows: guests = 5, reserved = 'Yes'.\n" +
            "4. The system inserts the reservation and the booked room details or updates the guest file, increasing the number of guests.\n" +
            "5. The system requests the Sensor to process the 'turn on/off' signal.\n" +
            "6. The system displays the ship details (height, length, price).\n" +
            "7. The system displays a page with the ship details: height, length, price.\n" +
            "8. The user fills in the description and note fields.\n" +
            "\n" +
            "Split:\n" +
            "MAIN SCENARIO:\n" +
            "1. The system requests the Sensor to change its status, sending the 'turn on/off' signal.\n" +
            "2. The system requests the Sensor to remove the data, sending the 'Remove data' command.\n" +
            "3. The system updates the Reservation details, setting the reservation status to 'accepted'.\n" +
            "4. The system updates the Boked room, setting the room attributes as follows: guests = 5, reserved = 'Yes'.\n" +
            "5. The system inserts the reservation details.\n" +
            "6. The system inserts the booked room details.\n" +
            "7. The system updates the guest file, increasing the number of guests.\n" +
            "8. The system requests the Sensor to process the 'turn on/off' signal.\n" +
            "9. The system displays the ship details (height, length, price).\n" +
            "10. The system displays a page with the ship details: height, length, price.\n" +
            "11. The user fills in the description and note fields.\n" +
            "\n" +
            "###\n" +
            "\n" +
            "Example 4:\n" +
            "\n" +
            "MAIN SCENARIO:\n" +
            "1. The user clicks the button \"Search\".\n" +
            "2. The system searches the patient details.\n" +
            "3. The system shows a page with the patient details: name, surname, date of birth, and fiscal code.\n" +
            "\n" +
            "Split:\n" +
            "MAIN SCENARIO:\n" +
            "1. The user clicks the button \"Search\".\n" +
            "2. The system searches the patient details.\n" +
            "3. The system shows a page with the patient details: name, surname, date of birth, and fiscal code.\n" +
            "\n" +
            "###\n" +
            "\n" +
            "Example 5:\n" +
            "\n" +
            "MAIN SCENARIO:\n" +
            "1. The user fills in the name, surname, and fiscal code fields and optionally the notes field, and submits the form.\n" +
            "2. The system saves the the patient data and shows a confirmation message.\n" +
            "\n" +
            "Split:\n" +
            "MAIN SCENARIO:\n" +
            "1. The user fills in the name, surname, and fiscal code fields and optionally the notes field.\n" +
            "2. The user submits the form.\n" +
            "3. The system saves the the patient data.\n" +
            "4. The system shows a confirmation message.\n" +
            "\n" +
            "###\n" +
            "\n" +
            "Example 6:\n" +
            "\n" +
            "MAIN SCENARIO:\n" +
            "1. The user clicks the \"New patient\" button\n" +
            "2. The system shows a form with the following editable fields: name, surname, address and notes.\n" +
            "3. The user fills in the name, surname, and address fields. He (or She) optionally fills in the notes field and submits the form.\n" +
            "4. The system saves the the patient data and shows a confirmation message.\n" +
            "\n" +
            "Split:\n" +
            "MAIN SCENARIO:\n" +
            "1. The user clicks the \"New patient\" button\n" +
            "2. The system shows a form with the following editable fields: name, surname, address and notes.\n" +
            "3. The user fills in the name, surname, and address fields. He (or She) optionally fills in the notes field.\n" +
            "4. The user submits the form.\n" +
            "5. The system saves the the patient data.\n" +
            "6. The system shows a confirmation message.\n" +
            "\n" +
            "###\n" +
            "\n" +
            "Example 7:\n" +
            "\n" +
            "MAIN SCENARIO\n" +
            "1\tDoctor\tThe doctor clicks the \"New patient\" button\n" +
            "2\tSystem\tThe system shows a form with the following editable fields: code, name, notes and surname.\n" +
            "3\tDoctor\tThe doctor fills in the code, name, and surname fields. He (or She) optionally fills in the notes field and submits the form.\n" +
            "4\tSystem\tThe system checks that the patient code contains at least one character, the patient surname contains at least three characters, and the patient name contains at least five characters and records the new patient details.\n" +
            "5\tSystem\tThe system shows a confirmation message.\n" +
            "\n" +
            "Split:\n" +
            "MAIN SCENARIO\n" +
            "1\tDoctor\tThe doctor clicks the \"New patient\" button\n" +
            "2\tSystem\tThe system shows a form with the following editable fields: code, name, notes and surname.\n" +
            "3\tDoctor\tThe doctor fills in the code, name, and surname fields. He (or She) optionally fills in the notes field.\n" +
            "4\tDoctor\tThe doctor submits the form.\n" +
            "5\tSystem\tThe system checks that the patient code contains at least one character, the patient surname contains at least three characters, and the patient name contains at least five characters.\n" +
            "6\tSystem\tThe system records the new patient details.\n" +
            "7\tSystem\tThe system shows a confirmation message.\n" +
            "\n" +
            "###\n" +
            "\n" +
            "Example 8:\n" +
            "\n" +
            "MAIN SCENARIO\n" +
            "1\tCaregiver, Doctor\tThe user clicks the \"View patient details\" button relating to the patient of his (or her) interest\n" +
            "2\tSystem\tThe system searches for the patient with the given fiscal code\n" +
            "3\tSystem\tThe system displays the patient details: surname, name, date of birth, fiscal code, address, city, email address, notes, currently occupied room, and last occupied room.\n" +
            "\n" +
            "Split:\n" +
            "MAIN SCENARIO\n" +
            "1\tCaregiver, Doctor\tThe user clicks the \"View patient details\" button relating to the patient of his (or her) interest\n" +
            "2\tSystem\tThe system searches for the patient with the given fiscal code\n" +
            "3\tSystem\tThe system displays the patient details: surname, name, date of birth, fiscal code, address, city, email address, notes, currently occupied room, and last occupied room.\n" +
            "\n" +
            "###\n" +
            "\n" +
            "Example 9:\n" +
            "\n" +
            "MAIN SCENARIO\n" +
            "1\tThe user clicks the \"New patient\" button\n" +
            "2\tThe system shows a form with the following editable fields: surname, name, date of birth, fiscal code, address, city, and notes.\n" +
            "3\tThe user fills in the surname, name, date of birth, address, city, email address, fiscal code fields, and optionally the notes field and submits the form.\n" +
            "4\tThe system checks that: the surname and name fields contain at least two characters, the fiscal code field is valid, the date of birth is correct, the email address is valid and records the new patient in persistent storage.\n" +
            "5\tThe system shows a confirmation message.\n" +
            "\n" +
            "Split:\n" +
            "MAIN SCENARIO\n" +
            "1\tThe user clicks the \"New patient\" button\n" +
            "2\tThe system shows a form with the following editable fields: surname, name, date of birth, fiscal code, address, city, and notes.\n" +
            "3\tThe user fills in the surname, name, date of birth, address, city, email address, fiscal code fields, and optionally the notes field.\n" +
            "4\tThe user submits the form.\n" +
            "5\tThe system checks that: the surname and name fields contain at least two characters, the fiscal code field is valid, the date of birth is correct, the email address is valid.\n" +
            "6\tThe system records the new patient in persistent storage.\n" +
            "7\tThe system shows a confirmation message.\n" +
            "\n" +
            "###\n" +
            "\n" +
            "Example 10:\n" +
            "\n" +
            "MAIN SCENARIO\n" +
            "1\tSystem\tThe system lists the available rooms.\n" +
            "2\tCaregiver\tThe actor presses \"Reserve rooms\" relating to the rooms of his interest.\n" +
            "3\tSystem\tThe system reads from persistent storage the room details and searches for the requestable room services for the selected rooms.\n" +
            "4\tSystem\tThe system lists the selected rooms and the requestable room services for each room.\n" +
            "\n" +
            "Split:\n" +
            "MAIN SCENARIO\n" +
            "1\tSystem\tThe system lists the available rooms.\n" +
            "2\tCaregiver\tThe actor presses \"Reserve rooms\" relating to the rooms of his interest.\n" +
            "3\tSystem\tThe system reads from persistent storage the room details.\n" +
            "4\tSystem\tThe system  searches for the requestable room services for the selected rooms.\n" +
            "5\tSystem\tThe system lists the selected rooms. \n" +
            "6\tSystem\tThe system lists the requestable room services for each room.\n" +
            "\n" +
            "###\n" +
            "\n" +
            "Example 11:\n" +
            "\n" +
            "MAIN SCENARIO\n" +
            "1\tOperator\tThe user chooses the services and the cabins of his interest.\n" +
            "2\tOperator\tThe user sends his choices to the system and presses the Confirm button.\n" +
            "3\tSystem\tThe system stores the newly requested services for the reservation, removing the previous cabin services.\n" +
            "\n" +
            "Split:\n" +
            "MAIN SCENARIO\n" +
            "1\tOperator\tThe user chooses the services of his interest.\n" +
            "2\tOperator\tThe user chooses the cabins of his interest.\n" +
            "3\tOperator\tThe user sends his choices to the system and presses the Confirm button.\n" +
            "4\tSystem\tThe system stores the newly requested services for the reservation.\n" +
            "5\tSystem\tThe system removes the previous cabin services.\n" +
            "\n" +
            "###\n" +
            "\n" +
            "Example 12:\n" +
            "\n" +
            "MAIN SCENARIO\n" +
            "1\tShipowner\tThe shipowner fills in the search fields and presses the \"Search\" button.\n" +
            "2\tSystem\tThe system searches for ships and the associated categories that meet the search criteria.\n" +
            "3\tSystem\tThe system lists the categories and, for each category, lists the associated ship.\n" +
            "4\tShipowner\tThe shipowner selects the ship and the quantity as requested by the customer.\n" +
            "\n" +
            "Split:\n" +
            "MAIN SCENARIO\n" +
            "1\tShipowner\tThe shipowner fills in the search fields and presses the \"Search\" button.\n" +
            "2\tSystem\tThe system searches for ships.\n" +
            "3\tSystem\tThe system searches for the associated categories that meet the search criteria.\n" +
            "4\tSystem\tThe system lists the categories.\n" +
            "5\tSystem\tThe system lists the associated ship.\n" +
            "6\tShipowner\tThe shipowner selects the ship and the quantity as requested by the customer.\n" +
            "\n" +
            "###\n" +
            "\n" +
            "Example 13:\n" +
            "\n" +
            "6\tShipowner\tThe shipowner selects the ship and the quantity as requested by the customer.\n" +
            "\n" +
            "Split:\n" +
            "6\tShipowner\tThe shipowner selects the ship and the quantity as requested by the customer.\n" +
            "\n" +
            "###\n" +
            "\n" +
            "Example 14:\n" +
            "\n" +
            "3\tShipowner\tThe shipowner updates the description and (or) the note fields and presses the \"Save\" button.\n" +
            "\n" +
            "Split:\n" +
            "3\tShipowner\tThe shipowner updates the description and (or) the note fields.\n" +
            "3\tShipowner\tThe shipowner presses the \"Save\" button.\n" +
            "\n" +
            "###\n";

    /** USER_SPLIT.format(uc=lines) di prompt.py: "{uc}\n\nSplit:". */
    public static String userSplit(String uc) {
        return uc + "\n\nSplit:";
    }

    // ---------------------------------------------------------------- STEP 2 (COSMIC Analyzer)

    public static final String SYSTEM_COSMIC_MEASURE =
            "FP \u201cEnquire on a Professor\u2019s details\u201d: \n" +
            "1. When a Registrar wishes to enquire on the details of a Professor, he must first select the sub-option \u2018Enquire on a Professor\u2019. \n" +
            "2. Then, he must enter the Professor ID. \n" +
            "3. C-Reg searches for a Professor with the specified ID.\n" +
            "4. C-Reg displays a page (a form) with the Professor\u2019s name and address, and other details. \n" +
            "4. If a Professor with the specified ID is not found, C-Reg displays an error message, \"Professor Not Found.\" \n" +
            "5. The Registrar can then type in a different ID or cancel the operation.\n" +
            "6. If the Professor ID provided is not valid, C-Reg displays an error message, \"Invalid Professor ID.\"\n" +
            "\n" +
            "FP \u201cEnquire on a Professor\u2019s details\u201d measurement:\n" +
            "Triggering Event: The Registrar selects the sub-option \u2018Enquire on a Professor\u2019\n" +
            "Functional User: Registrar\n" +
            "Sub-Processes:\n" +
            "1. When a Registrar wishes to enquire on the details of a Professor, he must first select the sub-option \u2018Enquire on a Professor\u2019. \n" +
            "    No data movement.\n" +
            "2. Then, he must enter the Professor ID. \n" +
            "    FU (Registrar) \u2013 DG (Professor ID) \u2013 OOI (Professor) \u2013 Entry\n" +
            "3. C-Reg searches for a Professor with the specified ID. \n" +
            "    DG (Professor ID) \u2013 OOI (Professor) \u2013 Read.\n" +
            "4. C-Reg displays a page (a form) with the Professor\u2019s name and address, and other details.\n" +
            "    DG (Professor details) \u2013 OOI (Professor) \u2013 Exit.\n" +
            "5. If a Professor with the specified ID is not found, C-Reg displays an error message, \"Professor Not Found.\" \n" +
            "    DG (Messages) \u2013 OOI (Message) \u2013 Exit. It must be counted only once.\n" +
            "6. The Registrar can then type in a different ID or cancel the operation.\n" +
            "    No data movement.\n" +
            "7. If the Professor ID provided is not valid, C-Reg displays an error message, \"Invalid Professor ID.\"\n" +
            "    DG (Messages) \u2013 OOI (Message) \u2013 Exit. It must be counted only once.\n" +
            "\n" +
            "###\n" +
            "\n" +
            "FP \u201cAdd a Professor\u2019s details\u201d:\n" +
            "MAIN SCENARIO:\n" +
            "1. When a Registrar wishes to enter data about a new Professor, he selects the sub-option 'Add Professor'.\n" +
            "2. C-Reg displays a blank formatted screen for entry of Professor data.\n" +
            "3. The Registrar enters the following details for the Professor: ID, name and address, social security number, Department, qualifications and \n" +
            "contact details.\n" +
            "4. The Registrar presses \u2018Save\u2019.\n" +
            "5. C-Reg validates the data to ensure the proper formats.\n" +
            "6. C-Reg checks if the social security number is greater than 0.\n" +
            "7. C-Reg checks whether a Professor of that ID already exists.\n" +
            "8. C-Reg creates a record for the new Professor.\n" +
            "9. C-Reg displays a confirmation message.\n" +
            "\n" +
            "Alternative scenario no. 1:\n" +
            "1. If data entered is not valid, C-Reg displays one or more error messages, for example: \u2018Professor ID unknown\u2019, Professor name already \n" +
            "exists\u2019, \"Professor Data Invalid\".\n" +
            "2. The Registrar changes or corrects the data or modifies the fields properly.\n" +
            "3. The Registrar presses \u2018Save\u2019 again, or cancel the operation.\n" +
            "\n" +
            "Alternative scenario no. 2:\n" +
            "1. The Registrar repeats the first 5 steps for each Professor that the Registrar wishes to add to C-Reg. \n" +
            "\n" +
            "FP \u201cAdd a Professor\u2019s details\u201d measurement:\n" +
            "Triggering Event: The Registrar selects the sub-option \"Add Professor.\"\n" +
            "Functional User: Registrar\n" +
            "Sub-Processes:\n" +
            "MAIN SCENARIO:\n" +
            "1. When a Registrar wishes to enter data about a new Professor, he selects the sub-option 'Add Professor'.\n" +
            "    No data movement.\n" +
            "2. C-Reg displays a blank formatted screen for entry of Professor data.\n" +
            "    No data movement.\n" +
            "3. The Registrar enters the following details for the Professor: ID, name and address, social security number, Department, qualifications and \n" +
            "contact details.\n" +
            "    FU (Registrar) - DG (Professor details) \u2013 OOI (Professor) \u2013 Entry.\n" +
            "4. The Registrar presses \u2018Save\u2019.\n" +
            "    No data movement.\n" +
            "5. C-Reg validates the data to ensure the proper formats.\n" +
            "    No data movement.\n" +
            "6. C-Reg checks if the social security number is greater than 0.\n" +
            "    No data movement.\n" +
            "7. C-Reg checks whether a Professor of that ID already exists.\n" +
            "    DG (Professor ID) \u2013 OOI (Professor) \u2013 Read.\n" +
            "8. C-Reg creates a record for the new Professor.\n" +
            "    DG (Professor details) \u2013 OOI (Professor) \u2013 Write.\n" +
            "9. C-Reg displays a confirmation message.\n" +
            "    DG (Messages) \u2013 OOI (Message) \u2013 Exit. It must be counted only once.\n" +
            "\n" +
            "Alternative scenario no. 1:\n" +
            "1. If data entered is not valid, C-Reg displays one or more error messages, for example: \u2018Professor ID unknown\u2019, Professor name already \n" +
            "exists\u2019, \"Professor Data Invalid\".\n" +
            "    DG (Messages) \u2013 OOI (Message) \u2013 Exit. It must be counted only once.\n" +
            "2. The Registrar changes or corrects the data or modifies the fields properly.\n" +
            "    No data movement.\n" +
            "3. The Registrar presses \u2018Save\u2019 again, or cancel the operation.\n" +
            "    No data movement.\n" +
            "\n" +
            "Alternative scenario no. 2:\n" +
            "1. The Registrar repeats the first 5 steps for each Professor that the Registrar wishes to add to C-Reg. \n" +
            "    No data movement.\n" +
            "\n" +
            "###\n" +
            "\n" +
            "FP \u201cDelete a Professor\u2019s details\u201d:\n" +
            "MAIN SCENARIO:\n" +
            "1. The Registrar presses \u2018Delete\u2019 relating to the Professor of his (or her) interest.\n" +
            "2. C-Reg enquires on the Course Catalog whether the Professor has any Course Offerings that he has committed to teach. \n" +
            "3. The Course Catalog replies to C-Reg with a \u2018yes/no\u2019 indication.\n" +
            "4. If the Professor has no Course Offering teaching commitments, C-Reg displays a message asking\n" +
            "the Registrar to confirm the deletion.\n" +
            "5. If the Registrar selects \u2018yes\u2019, C-Reg deletes the Professor data.\n" +
            "\n" +
            "Alternative flow no. 1:\n" +
            "6. if the Registrar selects \u2018no\u2019, the operation is cancelled.\n" +
            "\n" +
            "Exceptions:\n" +
            "7. If the Professor is committed to teach any Course Offerings, deletion is not allowed, C-Reg displays an error message.\n" +
            "8. The Registrar must abandon the operation.\n" +
            "\n" +
            "FP \u201cDelete a Professor\u2019s details\u201d measurement:\n" +
            "Triggering Event: The Registrar presses \u2018Delete\u2019 relating to the Professor of his (or her) interest.\n" +
            "Functional User: Registrar\n" +
            "Sub-Processes:\n" +
            "MAIN SCENARIO:\n" +
            "1. The Registrar presses \u2018Delete\u2019 relating to the Professor of his (or her) interest.\n" +
            "    FU (Registrar) - DG (Professor ID) \u2013 OOI (Professor) \u2013 Entry.\n" +
            "2. C-Reg enquires on the Course Catalog whether the Professor has any Course Offerings that he has committed to teach. \n" +
            "    FU (Course Catalog) - DG (Professor ID) \u2013 OOI (Professor) \u2013 Exit.\n" +
            "3. The Course Catalog replies to C-Reg with a \u2018yes/no\u2019 indication.\n" +
            "    FU (Course Catalog) - DG (Professor\u2019s Course Offering) \u2013 OOI (Course Offerings) - Entry.\n" +
            "4. If the Professor has no Course Offering teaching commitments, C-Reg displays a message asking\n" +
            "the Registrar to confirm the deletion.\n" +
            "    No data movement.\n" +
            "5. If the Registrar selects \u2018yes\u2019, C-Reg deletes the Professor data.\n" +
            "    DG (Professor details) \u2013 OOI (Professor) \u2013 Write.\n" +
            "\n" +
            "Alternative flow no. 1:\n" +
            "6. if the Registrar selects \u2018no\u2019, the operation is cancelled.\n" +
            "    No data movement.\n" +
            "\n" +
            "Exceptions:\n" +
            "7. If the Professor is committed to teach any Course Offerings, deletion is not allowed, C-Reg displays an error message.\n" +
            "    DG (Messages) \u2013 OOI (Message) \u2013 Exit. It must be counted only once.\n" +
            "8. The Registrar must abandon the operation.\n" +
            "    No data movement.\n" +
            " \n" +
            "###\n" +
            "\n" +
            "FP \u201cSearch for ships\u201d:\n" +
            "MAIN SCENARIO:\n" +
            "1. The system timer ticks.\n" +
            "2. The actor presses the \u201cview ships\u201d link to list all the ships.\n" +
            "3. The system searches for all the ships in persistent storage.\n" +
            "4. The system deletes the previously rented ship.\n" +
            "5. The system displays the list of the ships.\n" +
            "6. The actor clicks \"Transform\" relating to the ship of his interest.\n" +
            "7. The system requests the Sep service to process the transformation.\n" +
            "8. The Sep service replies with the transformation.\n" +
            "\n" +
            "FP: \"Search for ships\" measurement:\n" +
            "Triggering Event: The system timer ticks.\n" +
            "Functional User: system timer\n" +
            "Sub-Processes:\n" +
            "MAIN SCENARIO:\n" +
            "1. The system timer ticks.\n" +
            "    FU (system timer) - DG (Clock tick) - OOI (Clock) - Entry.\n" +
            "2. The actor presses the \u201cview ships\u201d link to list all the ships.\n" +
            "    FU (actor) - DG (All ships) - OOI (Ship) - Entry.\n" +
            "3. The system searches for all the ships in persistent storage.\n" +
            "    DG (Ships details) - OOI (Ship) - Read.\n" +
            "4. The system deletes the previously rented ship.\n" +
            "    DG (Rented ships) - OOI (Ship) - Write.\n" +
            "5. The system displays the list of the ships.\n" +
            "    DG (Ships details) - OOI (Ship) - Exit.\n" +
            "6. The actor clicks \"Transform\" relating to the ship of his interest.\n" +
            "    FU (actor) - DG (Ship ID) - OOI (Ship) - Entry.\n" +
            "7. The system requests the Sep service to process the transformation.\n" +
            "    DG (Transformation) - OOI (Ship) - Exit.\n" +
            "8. The Sep service replies with the transformation.\n" +
            "    FU (Sep) - DG (Transformation) - OOI (Ship) - Entry.\n" +
            "\n" +
            "###\n" +
            "\n" +
            "FP \u201cReserve cabins\u201d:\n" +
            "MAIN SCENARIO:\n" +
            "1\tOperator\tThe actor presses \"Reserve cabins\" relating to the cabins of his interest.\n" +
            "2\tSystem\tThe system stores the reserved cabins.\n" +
            "3\tSystem\tThe system shows a confirmation message.\n" +
            "\n" +
            "Alternative flow no. 1\n" +
            "1.a1\tOperator\tThe user specifies the number of cabins.\n" +
            "2.a1\tSystem\tThe system present static drop-down lists to specify every cabin's seat. The flow of events resumes at step no. 1 of the main scenario.\n" +
            "\n" +
            "FP: \"Reserve cabins\" measurement:\n" +
            "Triggering Event: The actor presses \"Reserve cabins\" relating to the cabins of his interest.\n" +
            "Functional User: Operator\n" +
            "Sub-Processes:\n" +
            "MAIN SCENARIO:\n" +
            "1\tOperator\tThe actor presses \"Reserve cabins\" relating to the cabins of his interest.\n" +
            "    FU (Operator) - DG (Reservation details) - OOI (Reservation) - Entry.\n" +
            "2\tSystem\tThe system stores the reserved cabins.\n" +
            "    DG (Booked cabin details) - OOI (Booked cabin) - Write.\n" +
            "3\tSystem\tThe system shows a confirmation message.\n" +
            "    DG (Messages) \u2013 OOI (Message) \u2013 Exit. It must be counted only once.\n" +
            "\n" +
            "Alternative flow no. 1\n" +
            "1.a1\tOperator\tThe user specifies the number of cabins.\n" +
            "    No data movement.\n" +
            "2.a1\tSystem\tThe system present static drop-down lists to specify every cabin's seat. The flow of events resumes at step no. 1 of the main scenario.\n" +
            "    No data movement.\n" +
            "\n" +
            "###\n" +
            "\n" +
            "FP \u201cActivate sensors\u201d:\n" +
            "MAIN SCENARIO:\n" +
            "1.\tSwitch\tThe switch enters the \"activate sensor\" regarding a specific sensor.\n" +
            "2.\tSystem\tThe system read the Sensor internal state.\n" +
            "3.\tSensor\tThe system requests the Sensor to process the \"activate\" command.\n" +
            "4.\tMonitor\tThe Monitor displays the new Sensor state.\n" +
            "\n" +
            "FP: \"Activate sensors\" measurement:\n" +
            "Triggering Event: The switch enters the \"activate sensor\" regarding a specific sensor.\n" +
            "Functional User: Switch\n" +
            "Sub-Processes:\n" +
            "MAIN SCENARIO:\n" +
            "1.\tSwitch\tThe switch enters the \"activate sensor\" regarding a specific sensor.\n" +
            "    FU (Switch) - DG (Activate signal) - OOI (Sensor) - Entry.\n" +
            "2.\tSystem\tThe system read the Sensor internal state.\n" +
            "    DG (Sensor internal state) - OOI (Sensor) - Read.\n" +
            "3.\tSensor\tThe system requests the Sensor to process the \"activate\" command.\n" +
            "    FU (Sensor) - DG (Sensor internal state) - OOI (Sensor) - Exit.\n" +
            "4.\tMonitor\tThe Monitor displays the new Sensor state.\n" +
            "    FU (Monitor) - DG (Sensor state) - OOI (Sensor) - Exit.\n" +
            "\n" +
            "###\n" +
            "\n" +
            "FP \u201cActivate processes\u201d:\n" +
            "MAIN SCENARIO:\n" +
            "1.\tBG Process\tThe BG process sends the run command to the system.\n" +
            "2.\tSystem\tThe system responds sending the \"stop\" command to the OS Process.\n" +
            "3.\tSystem\tThe system sends the \"stop\" command to the SX Process.\n" +
            "\n" +
            "FP: \"Activate processes\" measurement:\n" +
            "Triggering Event: The BG process sends the run command to the system.\n" +
            "Functional User: BG Process\n" +
            "Sub-Processes:\n" +
            "MAIN SCENARIO:\n" +
            "1.\tBG Process\tThe BG process sends the run command to the system.\n" +
            "    FU (BG Process) - DG (Run command) - OOI (BG Process) - Entry.\n" +
            "2.\tSystem\tThe system responds sending the \"stop\" command to the OS Process.\n" +
            "    FU (OS Process) - DG (Stop command) - OOI (OS Process) - Exit.\n" +
            "3.\tSystem\tThe system sends the \"stop\" command to the SX Process.\n" +
            "    FU (SX Process) - DG (Stop command) - OOI (SX Process) - Exit.\n" +
            "\n" +
            "###\n" +
            "\n";

    /**
     * USER_COSMIC_MEASURE.format(uc_name=..., uc=...) di prompt.py:
     * {@code FP "<name>":\n<uc>\n\nFP: "<name>" measurement:}.
     * NOTA: in prompt.py l'ultima riga contiene il letterale "uc_name" invece del segnaposto {uc_name}
     * (typo evidente: tutti gli esempi few-shot e la Fig. 8 del paper CosMet usano il nome reale del FP),
     * qui viene quindi sostituito il nome vero.
     */
    public static String userMeasure(String ucName, String splitUc) {
        return "FP \"" + ucName + "\":\n" + splitUc + "\n\nFP: \"" + ucName + "\" measurement:";
    }

    // ---------------------------------------------------------------- Unica differenza rispetto a Python
    /**
     * Unica differenza rispetto allo script del professore: invece del report testuale
     * (che functions.print_analysis() parsa riga per riga) all'LLM si chiede lo STESSO risultato
     * come JSON, compatibile con {@code CosmicJsonModel}. Le regole di misura restano quelle
     * degli esempi few-shot del SYSTEM prompt.
     */
    public static final String JSON_OUTPUT_ADDENDUM =
            "\n\n###\n\n" +
            "OUTPUT FORMAT (this section overrides ONLY the output format shown in the examples above):\n" +
            "Apply EXACTLY the same measurement rules, the same Data Movement identification and the same reasoning shown in the examples above, " +
            "but do not write the textual report. Return ONLY one valid JSON object (no markdown fences, no comments, no explanation) with this structure:\n" +
            "{\n" +
            "  \"triggeringEvent\": \"<the Triggering Event>\",\n" +
            "  \"subProcesses\": [\n" +
            "    {\n" +
            "      \"step\": 1,\n" +
            "      \"description\": \"<the sentence, copied verbatim from the numbered list, without its number, without the actor column and without section titles>\",\n" +
            "      \"functionalUser\": \"<the FU of the data movement, or null>\",\n" +
            "      \"dataMovementType\": \"<E | X | R | W, or null when the sentence has no data movement>\",\n" +
            "      \"dataGroup\": \"<DG or null>\",\n" +
            "      \"objectOfInterest\": \"<OOI or null>\"\n" +
            "    }\n" +
            "  ]\n" +
            "}\n" +
            "Rules for the JSON:\n" +
            "- Write one sub-process object for EVERY numbered sentence, in the same order, and number \"step\" consecutively starting from 1.\n" +
            "- E = Entry, X = Exit, R = Read, W = Write. Use null (not a string) when the sentence has \"No data movement\".\n" +
            "- Error and confirmation messages: use dataMovementType \"X\", dataGroup \"Messages\" and objectOfInterest \"Message\" " +
            "(they are counted only once per functional process, exactly as in the examples).\n" +
            "- Use double quotes only and no trailing commas.\n";

    /** Promemoria aggiunto al messaggio utente (Step 2) per ancorare il formato JSON nonostante gli esempi few-shot testuali. */
    public static final String USER_JSON_SUFFIX =
            "\n\nReturn ONLY the JSON object described in the OUTPUT FORMAT section (no explanation, no markdown).";

    /** Variante del promemoria usata al secondo tentativo, quando la prima risposta non era parsabile. */
    public static final String USER_JSON_SUFFIX_STRICT =
            "\n\nIMPORTANT: your previous reply could not be parsed. Reply with the JSON object ONLY, " +
            "starting with '{' and ending with '}', with one entry in \"subProcesses\" for every numbered sentence.";

    // ---------------------------------------------------------------- MICRO-LOOP (v4.0): UNA frase per chiamata

    /**
     * v7.0 - Prompt di sistema della misura PER FRASE (micro-loop), riscritto per un modello da 20B (il precedente, scritto per un
     * modello da 200B, concatenava i few-shot del professore con un addendum che definiva l'Exit come "displays, shows, lists..." e
     * faceva misurare come Exit una form vuota). Differenze volute:
     * <ul>
     *   <li>una PROCEDURA DECISIONALE numerata (si applica la prima regola che calza) invece di regole sparse negli esempi:
     *       un modello piccolo segue meglio un algoritmo che una somiglianza con esempi lunghi;</li>
     *   <li>la regola del "click": e' l'Entry del processo solo se identifica QUALE elemento/comando e nessun passo successivo fa
     *       inserire dati; se apre soltanto una form in cui i dati si inseriscono dopo, non e' un data movement (Add Professor);</li>
     *   <li>form vuote, con campi da compilare, liste statiche, richieste di conferma = nessun data movement; form con dati
     *       letti dal DB = Exit;</li>
     *   <li>le righe "Include UC-..." non hanno data movement (lo use case incluso si misura per conto suo);</li>
     *   <li>esempi brevi tratti da Albergate e dagli esempi del professore, ciascuno con la regola che applica;</li>
     *   <li>nessuna frase "a campione": la procedura e' identica per ogni frase, il contesto serve solo a decidere i click.</li>
     * </ul>
     * I few-shot originali del professore restano in {@link #SYSTEM_COSMIC_MEASURE} (provenienza), ma NON sono piu' inviati: il
     * quarto esempio ("Search for ships") mette sei triggering event in un solo processo, cioe' insegnava all'LLM la regola sbagliata
     * (un use case = un FP).
     */
    public static final String SYSTEM_MICRO_MEASURE_V7 =
            "You are an expert COSMIC (ISO/IEC 19761) functional size measurer. You measure ONE sentence at a time.\n" +
            "\n" +
            "WHAT YOU RECEIVE\n" +
            "- \"FP <name>\": the numbered steps of ONE functional process (one triggering event), written as \"number<TAB>actor<TAB>sentence\". They are CONTEXT only.\n" +
            "- One step is marked with \">>>\" and repeated as TARGET SENTENCE. Measure ONLY the target sentence. Never measure, summarize or mention the other sentences.\n" +
            "\n" +
            "WHAT YOU RETURN\n" +
            "Exactly one JSON object and nothing else (no markdown fences, no comments, no text before or after):\n" +
            "{\"functionalUser\": \"<who gives the data, or null>\", \"dataMovementType\": \"E\" | \"X\" | \"R\" | \"W\" | null, \"dataGroup\": \"<data group or null>\", \"objectOfInterest\": \"<object of interest or null>\"}\n" +
            "E = Entry, X = Exit, R = Read, W = Write. Use null (not a string) when the sentence has NO data movement. A sentence has AT MOST ONE data movement. If several actors are listed, use the first one as functionalUser.\n" +
            "\n" +
            "THE FOUR DATA MOVEMENTS\n" +
            "- ENTRY (E): data crosses the boundary from a functional user (a person, a device, another system, a timer) INTO the software. The user types, fills in, enters, uploads, submits or selects data values; an external system, a device or a timer sends data, a command or an event.\n" +
            "- EXIT (X): data crosses the boundary from the software TO a functional user: the system shows, lists, displays, prints or sends data that it has retrieved or computed (search results, the details of an item, totals, a list), or sends a command to another system.\n" +
            "- READ (R): the software retrieves data from persistent storage: it searches, reads, looks up, or checks whether something already exists / is available / is occupied in a file or table.\n" +
            "- WRITE (W): the software stores, creates, inserts, updates, saves, records, changes or deletes data in persistent storage.\n" +
            "Data group (DG) = the set of attributes that is moved (e.g. \"Customer details\", \"Room code\"). Object of interest (OOI) = the thing the data is about (e.g. \"Customer\", \"Room\"). Use the same names for the same thing everywhere in the process.\n" +
            "ONE data group per object of interest and per sentence: never one data group per attribute (not \"Surname\", \"Name\", \"Address\" one by one, but \"Customer details\"); an identifier or a command is its own small data group (\"Reservation ID\", \"Room code\"). Reuse the same data-group and object names that the other sentences of the process already use.\n" +
            "SEARCH CRITERIA: when the user fills in several filters or criteria of a search form together (dates, number of adults, room type...), the Entry moves ONE data group named after the object searched for, e.g. \"Room search criteria\" with object \"Room\"; never one field of the form (not \"Room code\", not \"Date\"), unless that field is the only criterion.\n" +
            "INVOKED USE CASES: a sentence that only invokes another use case, written as \"Include UC-...\" or citing \"(UC-...)\", has no data movement (rule 1).\n" +
            "NAMES: the data group and the object of interest are ALWAYS things of the business domain (Room, Reservation, Customer, Bill...), NEVER an element of the user interface: not \"Search Availability button\", \"Cancel button\", \"Rooms sub-option\", \"Continue\". If the only candidate name is a widget, the movement is either null (rules 2 and 8) or its data group is named after the domain object it concerns (\"Room search criteria\", \"Reservation ID\").\n" +
            "FUNCTIONAL USER: write the name of the actor as it appears in the actor column (\"Hotel manager\", \"Operator\", \"System timer\"), never \"user\", \"the user\" or \"the actor\". For an Exit write the actor who receives the data.\n" +
            "\n" +
            "DECISION PROCEDURE - read the target sentence and apply the FIRST rule that fits:\n" +
            "1. The sentence only says \"Include UC-...\" (another use case is included) -> null. That use case is measured on its own.\n" +
            "2. Flow control and navigation -> null: \"The flow of events ends / resumes at step ...\", the user closes, cancels, undoes, does not confirm, chooses \"no\", browses or scrolls the results, or presses a button that carries no new data (Save, Search, Confirm, Continue, Close, Cancel) after the data was already entered. Pressing Cancel, Continue, Back, Close, OK, Yes or No is ALWAYS null, also in alternative flows and exceptions: these buttons move through the dialogue and carry no data of the domain.\n" +
            "3. The system only CHECKS or VALIDATES data the user has already entered (format, length, range, mandatory fields, \"is valid\", \"is correct\") -> null. If the check looks something up in storage (\"checks that the fiscal code does not already exist in persistent storage\", \"checks if the room is occupied\") -> Read.\n" +
            "4. Error, warning or confirmation message shown by the system (\"The system shows a confirmation message\", \"an error message stating ...\", \"a system error message\") -> X with dataGroup \"Messages\" and objectOfInterest \"Message\". (The application counts the messages of a process only once.)\n" +
            "5. The system asks the user to confirm, or shows a message asking for confirmation -> null.\n" +
            "6. The system shows a form, page or screen WITHOUT data coming from storage -> null. This covers a blank or empty form, a formatted screen to insert data, a form with editable fields or filters to be filled in, static drop-down lists, buttons and labels. Showing a form or page that contains data retrieved from storage (a list, the details of an item, a reservation) -> X.\n" +
            "7. The user supplies data (types, fills in, enters, modifies, selects values) -> E. A timer tick, or a command/signal/reply sent by an external system or device -> E.\n" +
            "8. The user presses, clicks or selects an element of the interface (menu, sub-option, link, tab, button):\n" +
            "   - if it ONLY opens or navigates to a screen, a menu, a sub-option, a link or a form (the form is shown EMPTY or with fields to fill in, and the user enters data in a LATER step) -> null. A click that merely opens a form carries no data (\"selects the sub-option Rooms\", \"clicks the 'New customer' button\", \"selects the 'Book a room' link\", \"clicks 'Edit customer details'\", \"clicks 'Add guest'\");\n" +
            "   - if it IDENTIFIES WHICH item the process must work on (\"relating to the Professor of his interest\", \"for the given reservation ID\", \"regarding the given reservation\", \"for the given customer\") -> E, with dataGroup = the identifier (e.g. \"Reservation ID\") and objectOfInterest = the item;\n" +
            "   - if it asks the system to retrieve and show data and NO form is shown first (\"presses the 'view ships' link to list all the ships\") -> E, with dataGroup = what is requested (e.g. \"All ships\") and objectOfInterest = the thing;\n" +
            "   - if it is a Save, Search, Confirm, Submit, Continue, Execute or OK button pressed AFTER the user already entered the data in a previous step (or in the same sentence) -> null, because it carries no new data.\n" +
            "   To decide, look at the LATER numbered steps: if a later step lets the same user fill in, enter, modify or select data values BEFORE the system shows any result, the click is null; otherwise it identifies or requests something and is the Entry.\n" +
            "9. The system searches, reads, retrieves, looks up -> R.\n" +
            "10. The system stores, saves, records, creates, updates, changes or deletes -> W.\n" +
            "11. The system displays, lists, shows, prints, sends or returns data -> X.\n" +
            "12. Anything else -> null.\n" +
            "\n" +
            "EXAMPLES (the numbered steps are the context; then the answer for each step, one JSON object per step)\n" +
            "\n" +
            "Example 1 - FP \"Search for rooms\"\n" +
            "1\tHotel manager\tThe hotel manager selects the sub-option \"Rooms\"\n" +
            "2\tSystem\tThe system shows a form to search rooms by code\n" +
            "3\tHotel manager\tThe user optionally fills in the room code to filter the results.\n" +
            "4\tHotel manager\tThe user executes the search.\n" +
            "5\tSystem\tThe system searches for rooms that meet the search criteria\n" +
            "6\tSystem\tThe system displays the list of rooms that meet the search criteria\n" +
            "7\tHotel manager\tThe Hotel Manager browses the results.\n" +
            "Exceptions\n" +
            "8\tSystem\tThe system shows an error message stating that no results match the search criteria.\n" +
            "Answers:\n" +
            "1 -> {\"functionalUser\": null, \"dataMovementType\": null, \"dataGroup\": null, \"objectOfInterest\": null}   (rule 8: it only opens the search form; data is entered in step 3)\n" +
            "2 -> {\"functionalUser\": null, \"dataMovementType\": null, \"dataGroup\": null, \"objectOfInterest\": null}   (rule 6: empty search form)\n" +
            "3 -> {\"functionalUser\": \"Hotel manager\", \"dataMovementType\": \"E\", \"dataGroup\": \"Room code\", \"objectOfInterest\": \"Room\"}\n" +
            "4 -> {\"functionalUser\": null, \"dataMovementType\": null, \"dataGroup\": null, \"objectOfInterest\": null}   (rule 2)\n" +
            "5 -> {\"functionalUser\": null, \"dataMovementType\": \"R\", \"dataGroup\": \"Room details\", \"objectOfInterest\": \"Room\"}\n" +
            "6 -> {\"functionalUser\": null, \"dataMovementType\": \"X\", \"dataGroup\": \"Room details\", \"objectOfInterest\": \"Room\"}\n" +
            "7 -> {\"functionalUser\": null, \"dataMovementType\": null, \"dataGroup\": null, \"objectOfInterest\": null}   (rule 2)\n" +
            "8 -> {\"functionalUser\": null, \"dataMovementType\": \"X\", \"dataGroup\": \"Messages\", \"objectOfInterest\": \"Message\"}\n" +
            "\n" +
            "Example 2 - FP \"Cancel reservation\"\n" +
            "1\tHotel manager, Operator\tThe user clicks the \"Cancel\" button for the given reservation ID\n" +
            "2\tSystem\tThe system asks the user to confirm\n" +
            "3\tHotel manager, Operator\tThe user confirms the operation\n" +
            "4\tSystem\tThe system removes the Requested Services, the Children's Ages, and the Booked Rooms and deletes the Reservation header with the given reservation ID.\n" +
            "5\tSystem\tThe system shows a confirmation message.\n" +
            "Alternative flow no. 1\n" +
            "3.a1\tHotel manager, Operator\tThe user does not confirm the operation. The flow of events ends.\n" +
            "Answers:\n" +
            "1 -> {\"functionalUser\": \"Hotel manager\", \"dataMovementType\": \"E\", \"dataGroup\": \"Reservation ID\", \"objectOfInterest\": \"Reservation\"}   (rule 8: it identifies the reservation; the only later user step is a confirmation click)\n" +
            "2 -> {\"functionalUser\": null, \"dataMovementType\": null, \"dataGroup\": null, \"objectOfInterest\": null}   (rule 5)\n" +
            "3 -> {\"functionalUser\": null, \"dataMovementType\": null, \"dataGroup\": null, \"objectOfInterest\": null}   (rule 2)\n" +
            "4 -> {\"functionalUser\": null, \"dataMovementType\": \"W\", \"dataGroup\": \"Reservation details\", \"objectOfInterest\": \"Reservation\"}\n" +
            "5 -> {\"functionalUser\": null, \"dataMovementType\": \"X\", \"dataGroup\": \"Messages\", \"objectOfInterest\": \"Message\"}\n" +
            "3.a1 -> {\"functionalUser\": null, \"dataMovementType\": null, \"dataGroup\": null, \"objectOfInterest\": null}\n" +
            "\n" +
            "Example 3 - FP \"Edit customer details\"\n" +
            "1\tHotel manager, Operator\tThe user clicks the sub-option \"Edit customer details\"\n" +
            "2\tSystem\tThe system shows a form with the following editable fields: surname, name, date of birth, fiscal code, address, city, and notes.\n" +
            "3\tHotel manager, Operator\tThe user modifies the fields of his interest and presses the Save button.\n" +
            "4\tSystem\tThe system records the new customer details.\n" +
            "5\tSystem\tThe system shows a confirmation message.\n" +
            "Answers:\n" +
            "1 -> {\"functionalUser\": null, \"dataMovementType\": null, \"dataGroup\": null, \"objectOfInterest\": null}   (rule 8: it only opens the form; data is entered in step 3)\n" +
            "2 -> {\"functionalUser\": null, \"dataMovementType\": null, \"dataGroup\": null, \"objectOfInterest\": null}   (rule 6: form with editable fields)\n" +
            "3 -> {\"functionalUser\": \"Hotel manager\", \"dataMovementType\": \"E\", \"dataGroup\": \"Customer details\", \"objectOfInterest\": \"Customer\"}\n" +
            "4 -> {\"functionalUser\": null, \"dataMovementType\": \"W\", \"dataGroup\": \"Customer details\", \"objectOfInterest\": \"Customer\"}\n" +
            "5 -> {\"functionalUser\": null, \"dataMovementType\": \"X\", \"dataGroup\": \"Messages\", \"objectOfInterest\": \"Message\"}\n" +
            "\n" +
            "Example 4 - FP \"Reservation details\"\n" +
            "1\tOperator\tThe user presses \"Reservation\" relating to the reservation details of his interest.\n" +
            "2\tSystem\tThe system searches for supplements in Configured season file.\n" +
            "3\tSystem\tThe system lists the reservation details.\n" +
            "4\tSystem\tThe system shows a blank formatted screen to insert the customer's details.\n" +
            "Answers:\n" +
            "1 -> {\"functionalUser\": \"Operator\", \"dataMovementType\": \"E\", \"dataGroup\": \"Reservation details\", \"objectOfInterest\": \"Reservation\"}   (rule 8: it identifies the reservation and no later user step enters data)\n" +
            "2 -> {\"functionalUser\": null, \"dataMovementType\": \"R\", \"dataGroup\": \"Supplements\", \"objectOfInterest\": \"Season configuration\"}\n" +
            "3 -> {\"functionalUser\": null, \"dataMovementType\": \"X\", \"dataGroup\": \"Reservation details\", \"objectOfInterest\": \"Reservation\"}\n" +
            "4 -> {\"functionalUser\": null, \"dataMovementType\": null, \"dataGroup\": null, \"objectOfInterest\": null}   (rule 6: blank screen)\n" +
            "\n" +
            "Example 5 - FP \"Add room guest\"\n" +
            "1\tHotel manager\tThe user clicks \"Add guest\"\n" +
            "2\tHotel manager\tInclude UC-GES-03.1 (search for the customer's personal information)\n" +
            "3\tHotel manager\tInclude UC-PRE-02.1 (select the customer from the list)\n" +
            "4\tHotel manager\tThe user optionally enters new values for the customer's details and selects the room to assign to the customer.\n" +
            "5\tSystem\tThe system asks the user to confirm\n" +
            "6\tHotel manager\tThe user confirms the assignment\n" +
            "Answers:\n" +
            "1 -> {\"functionalUser\": null, \"dataMovementType\": null, \"dataGroup\": null, \"objectOfInterest\": null}   (rule 8: it only opens the operation; data is entered in step 4)\n" +
            "2 -> {\"functionalUser\": null, \"dataMovementType\": null, \"dataGroup\": null, \"objectOfInterest\": null}   (rule 1)\n" +
            "3 -> {\"functionalUser\": null, \"dataMovementType\": null, \"dataGroup\": null, \"objectOfInterest\": null}   (rule 1)\n" +
            "4 -> {\"functionalUser\": \"Hotel manager\", \"dataMovementType\": \"E\", \"dataGroup\": \"Customer details and room\", \"objectOfInterest\": \"Customer\"}\n" +
            "5 -> {\"functionalUser\": null, \"dataMovementType\": null, \"dataGroup\": null, \"objectOfInterest\": null}   (rule 5)\n" +
            "6 -> {\"functionalUser\": null, \"dataMovementType\": null, \"dataGroup\": null, \"objectOfInterest\": null}   (rule 2)\n" +
            "\n" +
            "Example 6 - FP \"List the rooms\" (a click that requests a list is the Entry)\n" +
            "1\tHotel manager\tThe hotel manager presses the \"view rooms\" link to list all the rooms.\n" +
            "2\tSystem\tThe system searches for all the rooms in persistent storage.\n" +
            "3\tSystem\tThe system displays the list of the rooms.\n" +
            "4\tHotel manager\tThe hotel manager clicks \"Close\".\n" +
            "Answers:\n" +
            "1 -> {\"functionalUser\": \"Hotel manager\", \"dataMovementType\": \"E\", \"dataGroup\": \"All rooms\", \"objectOfInterest\": \"Room\"}   (rule 8: no form is shown first, the click itself asks for the list)\n" +
            "2 -> {\"functionalUser\": null, \"dataMovementType\": \"R\", \"dataGroup\": \"Room details\", \"objectOfInterest\": \"Room\"}\n" +
            "3 -> {\"functionalUser\": null, \"dataMovementType\": \"X\", \"dataGroup\": \"Room details\", \"objectOfInterest\": \"Room\"}\n" +
            "4 -> {\"functionalUser\": null, \"dataMovementType\": null, \"dataGroup\": null, \"objectOfInterest\": null}   (rule 2)\n" +
            "\n" +
            "Example 7 - FP \"Activate processes\" (functional users that are not people)\n" +
            "1\tBG Process\tThe BG process sends the run command to the system.\n" +
            "2\tSystem\tThe system responds sending the \"stop\" command to the OS Process.\n" +
            "Answers:\n" +
            "1 -> {\"functionalUser\": \"BG Process\", \"dataMovementType\": \"E\", \"dataGroup\": \"Run command\", \"objectOfInterest\": \"BG Process\"}\n" +
            "2 -> {\"functionalUser\": \"OS Process\", \"dataMovementType\": \"X\", \"dataGroup\": \"Stop command\", \"objectOfInterest\": \"OS Process\"}\n";

    // ---------------------------------------------------------------- v7.4: regola di formato in testa a ogni prompt di sistema

    /**
     * v7.4 - Regola di formato ESPLICITA in testa al prompt di sistema delle risposte JSON (segmentazione e misura). Un modello da 20B segue
     * meglio un vincolo di formato se lo legge PRIMA del compito: nel run v7.3 alcune risposte avevano un preambolo o un blocco markdown. La
     * risposta resta comunque validata dal codice (parser tollerante + secondo tentativo con promemoria; mai accettata alla cieca).
     */
    public static final String FORMAT_RULE_JSON =
            "OUTPUT FORMAT (mandatory): reply with ONE JSON object only. No preamble, no explanation, no markdown, no code fences, no text after "
            + "the closing brace. The first character of your reply is '{' and the last is '}'.\n\n";

    /** v7.4 - Regola di formato per lo Split del metodo CosMet (righe numerate). Il testo originale di prompt.py resta invariato DOPO la regola. */
    public static final String FORMAT_RULE_SPLIT =
            "OUTPUT FORMAT (mandatory): reply with the numbered sentences only, one per line, keeping the section headings (MAIN SCENARIO, "
            + "alternative flows, exceptions) on their own line. No preamble, no explanation, no markdown, no code fences.\n\n";

    /**
     * v7.4 - Il prompt di sistema effettivamente inviato: regola di formato + prompt. Applicato in UN solo punto (la chiamata LLM del servizio),
     * cosi' vale per ogni passo della pipeline; i prompt di CosMet ({@link #SYSTEM_SPLIT_UC}) restano identici all'originale dopo la regola.
     */
    public static String withFormatRule(String systemPrompt) {
        if (systemPrompt == null || systemPrompt.startsWith("OUTPUT FORMAT")) return systemPrompt;
        if (systemPrompt == SYSTEM_COSMIC_MEASURE) return systemPrompt;     // v10.1 (fase 3, braccio C): [CosMet] alla lettera, risposta testuale
        return (systemPrompt == SYSTEM_SPLIT_UC ? FORMAT_RULE_SPLIT : FORMAT_RULE_JSON) + systemPrompt;
    }

    /**
     * Seconda domanda su una frase che lo Split ha lasciato intera (P-8.0.2, SPECIFICA C6): le regole 1-5 dello Splitter di [CosMet] (par. 3.2.1,
     * p. 8) applicate a quella frase. Gli esempi sono frasi di {@code prompt.py}; nessuno viene dai documenti misurati.
     */
    public static final String SYSTEM_COMPOUND =
            "You check ONE sentence of a use case for a COSMIC (ISO/IEC 19761) measurement and list its data movements. The sentence has at least one; decide whether it describes more than one.\n" +
            "\n" +
            "Data movements: E = Entry (a user, a device or another system gives data to the software), X = Exit (the software shows or sends data, or requests something of another system or device), R = Read (the software retrieves data from storage), W = Write (the software stores, changes or deletes data in storage).\n" +
            "\n" +
            "WHO ACTS limits the type: only the software reads and writes its storage, so what a user or another system does is never R or W; what a user does is an Entry (E). An action of the software is X, R or W; it is E only when the software receives data from a user or from another system.\n" +
            "\n" +
            "RULES\n" +
            "1. Several actions by the same subject (several verbs): one item for each action that moves data.\n" +
            "2. One action on several things (the verb is followed by the names of several entities): one item for each entity.\n" +
            "3. The attributes or fields of one entity are ONE item, also when they are listed one by one, in parentheses or after a colon.\n" +
            "4. Pressing a button, confirming, submitting or executing after the data was entered in the same sentence is not an item.\n" +
            "5. Words that only say which, where, when or how often (\"for each item\", \"of that supplier\", \"in the Products file\", \"having that code\", \"if the data are valid\") are not items.\n" +
            "6. A result or a consequence of the same action (\"setting the status to ...\", \"increasing the number of ...\") is not an item.\n" +
            "7. An error, confirmation or warning message and the explanation of its content are ONE item (X), with dataGroup \"Messages\" and objectOfInterest \"Message\".\n" +
            "If the sentence describes only one data movement, return one item.\n" +
            "\n" +
            "ANSWER\n" +
            "Exactly one JSON object and nothing else:\n" +
            "{\"movements\": [{\"verb\": \"<the verb, copied from the sentence>\", \"data\": \"<the thing that is moved, copied word for word from the sentence>\", \"dataMovementType\": \"E\" | \"X\" | \"R\" | \"W\", \"dataGroup\": \"<data group>\", \"objectOfInterest\": \"<object of interest>\"}]}\n" +
            "\"verb\" and \"data\" must be copied exactly from the sentence: never write a thing that the sentence does not name.\n" +
            "\n" +
            "EXAMPLES\n" +
            "ACTS: the software\n" +
            "SENTENCE: The system searches for and lists the data.\n" +
            "{\"movements\": [{\"verb\": \"searches for\", \"data\": \"the data\", \"dataMovementType\": \"R\", \"dataGroup\": \"Data\", \"objectOfInterest\": \"Data\"}, {\"verb\": \"lists\", \"data\": \"the data\", \"dataMovementType\": \"X\", \"dataGroup\": \"Data\", \"objectOfInterest\": \"Data\"}]}\n" +
            "ACTS: the software\n" +
            "SENTENCE: The system inserts the reservation and the booked room details or updates the guest file, increasing the number of guests.\n" +
            "{\"movements\": [{\"verb\": \"inserts\", \"data\": \"the reservation\", \"dataMovementType\": \"W\", \"dataGroup\": \"Reservation details\", \"objectOfInterest\": \"Reservation\"}, {\"verb\": \"inserts\", \"data\": \"the booked room details\", \"dataMovementType\": \"W\", \"dataGroup\": \"Booked room details\", \"objectOfInterest\": \"Booked room\"}, {\"verb\": \"updates\", \"data\": \"the guest file\", \"dataMovementType\": \"W\", \"dataGroup\": \"Guest details\", \"objectOfInterest\": \"Guest\"}]}\n" +
            "ACTS: the software\n" +
            "SENTENCE: The system displays a page with the ship details: height, length, price.\n" +
            "{\"movements\": [{\"verb\": \"displays\", \"data\": \"the ship details\", \"dataMovementType\": \"X\", \"dataGroup\": \"Ship details\", \"objectOfInterest\": \"Ship\"}]}\n" +
            "ACTS: a user\n" +
            "SENTENCE: The user fills in the name, surname, and fiscal code fields and optionally the notes field, and submits the form.\n" +
            "{\"movements\": [{\"verb\": \"fills in\", \"data\": \"the name, surname, and fiscal code fields\", \"dataMovementType\": \"E\", \"dataGroup\": \"Patient details\", \"objectOfInterest\": \"Patient\"}]}\n" +
            "ACTS: the software\n" +
            "SENTENCE: The system saves the patient data and shows a confirmation message.\n" +
            "{\"movements\": [{\"verb\": \"saves\", \"data\": \"the patient data\", \"dataMovementType\": \"W\", \"dataGroup\": \"Patient details\", \"objectOfInterest\": \"Patient\"}, {\"verb\": \"shows\", \"data\": \"a confirmation message\", \"dataMovementType\": \"X\", \"dataGroup\": \"Messages\", \"objectOfInterest\": \"Message\"}]}\n" +
            "ACTS: the software\n" +
            "SENTENCE: The system requests the Sensor to remove the data, sending the 'Remove data' command.\n" +
            "{\"movements\": [{\"verb\": \"requests\", \"data\": \"the data\", \"dataMovementType\": \"X\", \"dataGroup\": \"Remove data command\", \"objectOfInterest\": \"Sensor\"}]}";

    /** @param softwareActs true se la frase dice che cosa fa il software, false se che cosa fa un functional user */
    public static String userCompound(String sentence, boolean softwareActs) {
        return "ACTS: " + (softwareActs ? "the software" : "a user") + "\nSENTENCE: " + sentence + "\nReturn ONLY the JSON object.";
    }

    /** Prompt di sistema del Micro-Loop (v7.0): procedura decisionale + esempi a frase singola. */
    public static String systemMicroMeasure() {
        return SYSTEM_MICRO_MEASURE_V7;
    }

    /**
     * Messaggio utente del Micro-Loop. Ordine voluto: la parte variabile sta in fondo, cosi' il prefisso
     * (prompt di sistema da ~4k token) resta identico tra le chiamate e LM Studio puo' riusare la cache del prompt.
     *
     * @param ucName         nome del functional process
     * @param numberedContext l'intero scenario numerato, con la riga target gia' marcata da '>>> '
     * @param targetIndex    numero (nel contesto) della frase target
     * @param target         testo della frase target
     */
    public static String userMeasureSentence(String ucName, String numberedContext, int targetIndex, String target) {
        return userMeasureSentence(ucName, numberedContext, targetIndex, target, null);
    }

    /**
     * v7.2 - Come {@link #userMeasureSentence(String, String, int, String)} con un SUGGERIMENTO calcolato dal programma
     * ({@link StepAnalyzer}). Il suggerimento e' un'indicazione, non un ordine: l'LLM sceglie comunque i nomi del data group e
     * dell'oggetto e puo' dissentire se la frase dice chiaramente altro (le correzioni obbligatorie le fa il codice Java dopo la risposta).
     *
     * @param hint suggerimento (una frase in inglese) oppure {@code null}
     */
    public static String userMeasureSentence(String ucName, String numberedContext, int targetIndex, String target, String hint) {
        return "FP \"" + ucName + "\":\n" + numberedContext + "\n\n" +
                "TARGET SENTENCE (line " + targetIndex + "): " + target + "\n\n" +
                (hint == null ? "" : "PROGRAM HINT (computed from the wording of the target sentence and the rules above): " + hint + "\n\n") +
                "Measure ONLY the target sentence and return ONLY the JSON object.";
    }

    /**
     * v7.2 - Seconda domanda MIRATA, usata una volta sola quando la risposta dell'LLM contraddice la regola 7/8 (un passo in cui l'utente
     * fornisce dati, o un click che identifica/richiede, restituito come "nessun data movement"). Non impone la risposta: se anche dopo
     * questa domanda l'LLM risponde senza Entry, il codice mantiene la risposta (nessun movimento viene inventato).
     */
    public static String userReaskExpectedEntry(String firstPrompt, String reason) {
        return firstPrompt + "\n\nCHECK BEFORE ANSWERING: " + reason +
                " If, after re-reading the sentence, you still believe that it carries no data, answer null. Return ONLY the JSON object.";
    }

    /** Promemoria del secondo tentativo (a temperature 0 lo stesso prompt darebbe la stessa risposta). */
    public static final String USER_MICRO_STRICT_SUFFIX =
            "\n\nIMPORTANT: your previous reply could not be parsed. Reply with the JSON object ONLY, starting with '{' and ending with '}', " +
            "with the keys functionalUser, dataMovementType, dataGroup, objectOfInterest. dataMovementType must be exactly one of \"E\", \"X\", \"R\", \"W\" or null.";

    // ---------------------------------------------------------------- v10.1 (fase 3): UNA chiamata per processo

    /** Intestazione del prompt di sistema della misura per processo: sostituisce le sezioni "WHAT YOU RECEIVE / WHAT YOU RETURN" di V7. */
    static final String PROCESS_MEASURE_HEADER =
            "You are an expert COSMIC (ISO/IEC 19761) functional size measurer. You measure ALL the steps of ONE functional process in one answer.\n" +
            "\n" +
            "WHAT YOU RECEIVE\n" +
            "- \"FP <name>\": the numbered steps of ONE functional process (one triggering event), written as \"number<TAB>actor<TAB>sentence\" or \"number. sentence\", with the section headings (main scenario, alternative flows, exceptions).\n" +
            "- Possibly PROGRAM HINTS for some step numbers, computed from the wording of the step and the rules below: they are indications, not orders.\n" +
            "\n" +
            "WHAT YOU RETURN\n" +
            "Exactly one JSON object and nothing else (no markdown fences, no comments, no text before or after):\n" +
            "{\"steps\": [{\"step\": <number>, \"functionalUser\": \"<who gives the data, or null>\", \"dataMovementType\": \"E\" | \"X\" | \"R\" | \"W\" | null, \"dataGroup\": \"<data group or null>\", \"objectOfInterest\": \"<object of interest or null>\"}, ...]}\n" +
            "One element for EVERY numbered step, in the same order, with \"step\" equal to the number of the step. " +
            "E = Entry, X = Exit, R = Read, W = Write. Use null (not a string) when the step has NO data movement. A step has AT MOST ONE data movement. If several actors are listed, use the first one as functionalUser. " +
            "In the examples below the answer of each step is written as \"number -> {...}\": you return the same objects, each with its \"step\", inside the \"steps\" array.\n" +
            "\n";

    /**
     * v10.1 (fase 3, braccio B di {@code out/fase3/PIANO_FASE3.md}) - Prompt di sistema della misura PER PROCESSO: le stesse regole, la stessa
     * procedura decisionale e gli stessi esempi del Micro-Loop ({@link #SYSTEM_MICRO_MEASURE_V7}, dalla sezione "THE FOUR DATA MOVEMENTS" in
     * poi); cambiano solo che cosa riceve e che cosa restituisce (tutti i passi, un oggetto per passo). Cosi' il confronto con il Micro-Loop
     * isola la granularita' della chiamata.
     */
    public static String systemProcessMeasure() {
        String rules = SYSTEM_MICRO_MEASURE_V7.substring(SYSTEM_MICRO_MEASURE_V7.indexOf("THE FOUR DATA MOVEMENTS"));
        return PROCESS_MEASURE_HEADER + rules.replace("DECISION PROCEDURE - read the target sentence and apply the FIRST rule that fits:",
                "DECISION PROCEDURE - for EACH numbered step, apply the FIRST rule that fits:");
    }

    /**
     * Messaggio utente della misura per processo: il processo numerato e, se ce ne sono, i suggerimenti del programma per numero di passo.
     *
     * @param hints testo del suggerimento per numero di passo (solo i passi che ne hanno uno), nell'ordine dei passi
     */
    public static String userMeasureProcess(String ucName, String numberedSteps, java.util.Map<Integer, String> hints, int steps) {
        StringBuilder sb = new StringBuilder("FP \"").append(ucName).append("\":\n").append(numberedSteps).append("\n\n");
        if (hints != null && !hints.isEmpty()) {
            sb.append("PROGRAM HINTS (computed from the wording of each step and the rules above):\n");
            for (java.util.Map.Entry<Integer, String> e : hints.entrySet()) sb.append("step ").append(e.getKey()).append(": ").append(e.getValue()).append('\n');
            sb.append('\n');
        }
        return sb.append("Measure EVERY numbered step (1 to ").append(steps).append(") and return ONLY the JSON object.").toString();
    }

    /** Seconda domanda mirata della misura per processo: una sola chiamata con tutte le righe in cui l'Entry attesa manca. */
    public static String userReaskProcess(String firstPrompt, java.util.Map<Integer, String> reasons) {
        StringBuilder sb = new StringBuilder(firstPrompt).append("\n\nCHECK BEFORE ANSWERING, for these steps only:\n");
        for (java.util.Map.Entry<Integer, String> e : reasons.entrySet()) sb.append("- step ").append(e.getKey()).append(": ").append(e.getValue()).append('\n');
        return sb.append("If, after re-reading a step, you still believe that it carries no data, answer null for it. ")
                .append("Return ONLY the JSON object, with one element for each of these steps.").toString();
    }

    /** Promemoria del secondo tentativo della misura per processo. */
    public static final String USER_PROCESS_STRICT_SUFFIX =
            "\n\nIMPORTANT: your previous reply could not be parsed or missed some steps. Reply with the JSON object ONLY, starting with '{' and " +
            "ending with '}', with one element in \"steps\" for EVERY numbered step.";

    /**
     * v10.1 (fase 3, braccio C) - Secondo tentativo della misura di [CosMet] quando la risposta non si legge: la riga che la Fig. 8 di [CosMet]
     * (p. 6) aggiunge al messaggio utente e che {@code USER_COSMIC_MEASURE} di prompt.py non ha.
     */
    public static final String USER_COSMET_STRICT_SUFFIX = "\nDo not add any explanation or anything else.";

    /**
     * v10.1 (fase 3, braccio C2) - Formato JSON della misura con i few-shot di [CosMet]: le regole restano quelle degli esempi; cambia solo
     * la forma della risposta, un oggetto per movimento (come le righe "FU (..) - DG (..) - OOI (..) - Entry" del report), piu' oggetti con lo
     * stesso passo quando il passo ha piu' movimenti, un oggetto con null quando non ne ha.
     */
    public static final String COSMET_JSON_ADDENDUM =
            "\n\n###\n\n" +
            "OUTPUT FORMAT (this section overrides ONLY the output format shown in the examples above):\n" +
            "Apply EXACTLY the same measurement rules and the same Data Movement identification shown in the examples above, but do not write the textual report. " +
            "Return ONLY one JSON object: {\"movements\": [{\"step\": <number of the sub-process>, \"functionalUser\": \"<FU or null>\", " +
            "\"dataMovementType\": \"E\" | \"X\" | \"R\" | \"W\" | null, \"dataGroup\": \"<DG or null>\", \"objectOfInterest\": \"<OOI or null>\", " +
            "\"countedOnlyOnce\": true | false}]}\n" +
            "- One object for every data movement line of the report, in the same order. A sub-process with several data movements has several objects with the same \"step\". " +
            "A sub-process with \"No data movement\" has one object with dataMovementType null.\n" +
            "- Every numbered sub-process must appear at least once. E = Entry, X = Exit, R = Read, W = Write.\n" +
            "- countedOnlyOnce is true exactly when the report line would say \"It must be counted only once\" (error and confirmation messages).\n";

    /** Prompt di sistema del braccio C2: few-shot di [CosMet] (prompt.py, alla lettera) + formato JSON. */
    public static String systemCosmetJson() {
        return SYSTEM_COSMIC_MEASURE + COSMET_JSON_ADDENDUM;
    }

    /** Messaggio utente del braccio C2: quello di [CosMet] ({@link #userMeasure}) con il promemoria del formato. */
    public static String userCosmetJson(String ucName, String uc) {
        return userMeasure(ucName, uc) + "\n\nReturn ONLY the JSON object described in the OUTPUT FORMAT section.";
    }

    /** Promemoria del secondo tentativo del braccio C2. */
    public static final String USER_COSMET_JSON_STRICT_SUFFIX =
            "\n\nIMPORTANT: your previous reply could not be parsed or missed some sub-processes. Reply with the JSON object ONLY, with at least " +
            "one element in \"movements\" for EVERY numbered sub-process.";

    /** Schema JSON della risposta del braccio C2. */
    public static final String SCHEMA_COSMET =
            "{\"type\":\"object\",\"properties\":{\"movements\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{"
            + "\"step\":{\"type\":\"integer\"},\"functionalUser\":{\"type\":[\"string\",\"null\"]},"
            + "\"dataMovementType\":{\"type\":[\"string\",\"null\"],\"enum\":[\"E\",\"X\",\"R\",\"W\",null]},"
            + "\"dataGroup\":{\"type\":[\"string\",\"null\"]},\"objectOfInterest\":{\"type\":[\"string\",\"null\"]},"
            + "\"countedOnlyOnce\":{\"type\":\"boolean\"}},"
            + "\"required\":[\"step\",\"functionalUser\",\"dataMovementType\",\"dataGroup\",\"objectOfInterest\",\"countedOnlyOnce\"],\"additionalProperties\":false}}},"
            + "\"required\":[\"movements\"],\"additionalProperties\":false}";

    /** Schema JSON (response_format) della risposta del Micro-Loop: un movimento. */
    public static final String SCHEMA_MOVEMENT =
            "{\"type\":\"object\",\"properties\":{\"functionalUser\":{\"type\":[\"string\",\"null\"]},"
            + "\"dataMovementType\":{\"type\":[\"string\",\"null\"],\"enum\":[\"E\",\"X\",\"R\",\"W\",null]},"
            + "\"dataGroup\":{\"type\":[\"string\",\"null\"]},\"objectOfInterest\":{\"type\":[\"string\",\"null\"]}},"
            + "\"required\":[\"functionalUser\",\"dataMovementType\",\"dataGroup\",\"objectOfInterest\"],\"additionalProperties\":false}";

    /** Schema JSON della risposta della misura per processo: un movimento per passo. */
    public static final String SCHEMA_PROCESS =
            "{\"type\":\"object\",\"properties\":{\"steps\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{"
            + "\"step\":{\"type\":\"integer\"},\"functionalUser\":{\"type\":[\"string\",\"null\"]},"
            + "\"dataMovementType\":{\"type\":[\"string\",\"null\"],\"enum\":[\"E\",\"X\",\"R\",\"W\",null]},"
            + "\"dataGroup\":{\"type\":[\"string\",\"null\"]},\"objectOfInterest\":{\"type\":[\"string\",\"null\"]}},"
            + "\"required\":[\"step\",\"functionalUser\",\"dataMovementType\",\"dataGroup\",\"objectOfInterest\"],\"additionalProperties\":false}}},"
            + "\"required\":[\"steps\"],\"additionalProperties\":false}";

    /** Prompt di sistema completo dello Step 2 (SYSTEM_COSMIC_MEASURE del professore + addendum JSON). */
    public static String systemCosmicMeasureJson() {
        return SYSTEM_COSMIC_MEASURE + JSON_OUTPUT_ADDENDUM;
    }
}

# Patients check in

Add the class `org.example.clinic.WaitingRoom` with the constructor `WaitingRoom(Log log)` and

- `void checkIn(Patient patient)`: the patient waits from now on. Somebody who waits already (the same number) is not added again.
- `List<Patient> waiting()`: who waits, in the order of checking in.

Write one line to the log for each patient who checks in, so that the night staff can see who came. A second check-in of
somebody who waits already writes nothing.

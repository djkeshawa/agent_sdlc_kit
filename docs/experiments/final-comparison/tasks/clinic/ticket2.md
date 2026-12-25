# Call the next patient

Add the class `org.example.clinic.CallDesk` with the constructor `CallDesk(WaitingRoom room, Log log)` and
`Optional<Patient> callNext()`. It calls the patient whose turn it is and takes them out of the waiting room: urgent patients
first, otherwise who has waited longest. With nobody waiting it returns an empty result and writes nothing.

Write one line to the log for each call, so that the night staff can see who was called.
